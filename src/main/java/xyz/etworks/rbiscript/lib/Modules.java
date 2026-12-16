package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.Version;
import xyz.etworks.rbiscript.runtime.*;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** The standard library: sys, sh, pkg, hw, env, fs, json, http, time, math, term, and rbi's own modules. */
public final class Modules {

    private Modules() {
    }

    public static void install(Interpreter in) {
        RModule sh = SysLib.shell(in);
        RModule pkg = SysLib.pkg(in);
        RModule hw = SysLib.hw(in);
        RModule env = env(in);
        RModule sys = sys(in);
        sys.val("shell", sh).val("pkg", pkg).val("hw", hw).val("env", env);
        RModule fs = fs(in);
        RModule json = json(in);
        RModule http = http(in);
        RModule time = time(in);
        RModule math = math(in);
        RModule term = term(in);
        RModule events = events(in);
        RModule net = net(in);
        sys.val("net", net).val("events", events).val("services", services(in)).val("state", state(in))
                .val("caps", capsModule(in));
        RModule rose = RbiLib.rose(in);
        RModule crate = RbiLib.crate(in);
        RModule weather = RbiLib.weather(in);
        RModule baafetch = RbiLib.baafetch(in, hw);
        RModule rbi = new RModule("rbi", "RBIndustries: rose, crate, weather and baafetch")
                .val("rose", rose).val("crate", crate).val("weather", weather).val("baafetch", baafetch)
                .val("version", Version.VERSION);

        Map<String, RModule> std = in.stdModules;
        std.put("sys", sys);
        std.put("fs", fs);
        std.put("json", json);
        std.put("http", http);
        std.put("time", time);
        std.put("math", math);
        std.put("term", term);
        std.put("rbi", rbi);
        std.put("env", env);
        std.put("sh", sh);
        std.put("pkg", pkg);
        std.put("hw", hw);
        std.put("rose", rose);
        std.put("crate", crate);
        std.put("weather", weather);
        std.put("baafetch", baafetch);
        std.put("events", events);
        std.put("net", net);
        std.put("rules", xyz.etworks.rbiscript.runtime.Rules.module(in));
        std.put("ui", ui(in));
        std.put("cap", Cap.module(in));
        std.put("mem", Ffi.module(in));
        std.put("asm", Asm.module(in));
        std.put("kernel", Kernel.module(in));
        std.put("ai", Ai.module(in)); // off until a script turns it on (see Ai)

        Env g = in.globals;
        for (var e : std.entrySet()) g.define(e.getKey(), e.getValue(), false);
        g.define("shell", sh, false);
        g.define("file", fs, false);
        g.define("File", fs, false);
        g.define("Json", json, false);
        g.define("Math", math, false);
        g.define("now", new NativeFn("now", a -> ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)), false);
    }

    // ============================================================================================== sys

    @SuppressWarnings("unchecked")
    static RModule sys(Interpreter in) {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String os = osName.startsWith("win") ? "windows" : osName.contains("mac") ? "macos" : osName.contains("linux") ? "linux" : osName;
        RModule m = new RModule("sys", "this computer and this program");
        m.val("os", os)
                .val("arch", System.getProperty("os.arch"))
                .val("args", (List<Object>) (List<?>) in.scriptArgs)
                .val("is_linux", os.equals("linux"))
                .val("is_windows", os.equals("windows"))
                .val("is_mac", os.equals("macos"))
                .val("version", Version.VERSION)
                .val("java", System.getProperty("java.version"))
                .val("home", RPath.of(System.getProperty("user.home")))
                .val("user", System.getProperty("user.name"))
                .val("pid", ProcessHandle.current().pid())
                .val("cpu_count", (long) Runtime.getRuntime().availableProcessors())
                .fn("hostname", a -> {
                    try {
                        return InetAddress.getLocalHost().getHostName();
                    } catch (IOException e) {
                        String h = System.getenv("HOSTNAME");
                        return h == null ? System.getenv("COMPUTERNAME") : h;
                    }
                })
                .fn("cwd", a -> new RPath(in.cwd))
                .fn("is_root", a -> Shell.isRoot())
                .fn("exit", a -> {
                    throw new Builtins.ExitSignal((int) a.integer(0, "code", 0));
                })
                .fn("uptime", a -> new Quantity(SysLib.uptimeSeconds(), "sec", true))
                .fn("processes", a -> SysLib.processes(in))
                .fn("service", a -> in.runningService)
                .fn("script", a -> in.mainSource == null || in.mainSource.path() == null ? null : new RPath(in.mainSource.path()));
        return m;
    }

    static RModule env(Interpreter in) {
        RModule m = new RModule("env", "environment variables (also $NAME), and env(packages: [...]) for with");
        Environments.addTo(in, m);
        m.fn("get", a -> {
            Caps.env(a.str(0));
            Object v = in.getenv(a.str(0));
            return v == null ? a.get(1, null) : v;
        }).fn("set", a -> {
            Caps.env(a.str(0));
            in.envOverrides.put(a.str(0), Values.str(a.get(1)));
            return null;
        }).fn("has", a -> {
            Caps.env(a.str(0));
            return in.getenv(a.str(0)) != null;
        })
                .fn("all", a -> {
                    RTable t = new RTable();
                    for (var e : new java.util.TreeMap<>(System.getenv()).entrySet()) t.map.put(e.getKey(), e.getValue());
                    t.map.putAll(in.envOverrides);
                    if (Caps.limited()) t.map.keySet().removeIf(k -> !Caps.envAllowed(Values.str(k))); // only what it may see
                    return t;
                });
        return m;
    }

    // ============================================================================================== fs

    /**
     * {@code fs.watch(path) { |change| ... }}: calls the block when a file in the folder (or the file itself) is
     * created, changed or deleted, with {kind: :created/:changed/:deleted, path, name}. Changes to one file within
     * 150 ms count once (editors often save in several steps). {@code recursive: true} watches subfolders too.
     * Returns a handle whose {@code stop()} ends the watch; the program keeps running while a watch is on.
     */
    static Object watch(Interpreter in, CallArgs a) {
        Path target = Fs.path(in, a.get(0)).toAbsolutePath().normalize();
        RCallable fn = a.block != null ? a.block : a.fnArg(1);
        boolean recursive = a.flag("recursive", false);
        if (!Disk.exists(target)) throw RbisException.of("FileNotFound", "Can't watch " + target + ": it doesn't exist.");
        Path dir = Disk.isDirectory(target) ? target : target.getParent();
        Path onlyFile = Disk.isDirectory(target) ? null : target;
        java.nio.file.WatchService ws;
        try {
            ws = dir.getFileSystem().newWatchService();
            List<Path> dirs = new ArrayList<>(List.of(dir));
            if (recursive && onlyFile == null) {
                try (var walk = Disk.walk(dir)) {
                    walk.filter(Files::isDirectory).filter(p -> !p.equals(dir)).forEach(dirs::add);
                }
            }
            for (Path d : dirs) register(ws, d);
        } catch (IOException e) {
            throw RbisException.of("IOError", "Can't watch " + target + ": " + e.getMessage());
        }
        // files that already exist: a "created" for one of them is a save that replaced it (editors and fs.write
        // write a new file and move it into place), so it's reported as changed
        java.util.Set<Path> known = new java.util.HashSet<>();
        try (var walk = recursive ? Disk.walk(dir) : Disk.list(dir)) {
            walk.forEach(known::add);
        } catch (IOException ignored) {
            // nothing known yet
        }
        java.util.concurrent.atomic.AtomicBoolean on = new java.util.concurrent.atomic.AtomicBoolean(true);
        in.keepAlive.incrementAndGet();
        Thread t = Thread.ofPlatform().daemon().name("rbis-watch").start(() -> {
            java.util.Map<Path, String> pending = new java.util.LinkedHashMap<>();
            try {
                while (on.get()) {
                    var key = ws.poll(pending.isEmpty() ? 500 : 150, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (key == null) {
                        // quiet for a moment: report what piled up
                        for (var e : pending.entrySet()) {
                            RTable change = new RTable();
                            change.put("kind", Sym.of(e.getValue()));
                            change.put("path", new RPath(e.getKey()));
                            change.put("name", e.getKey().getFileName().toString());
                            in.runLater("fs.watch", () -> fn.call(in, CallArgs.of(in, change)));
                        }
                        pending.clear();
                        continue;
                    }
                    Path base = (Path) key.watchable();
                    for (var ev : key.pollEvents()) {
                        if (!(ev.context() instanceof Path rel)) continue;
                        Path p = base.resolve(rel);
                        if (onlyFile != null && !p.equals(onlyFile)) continue;
                        String kind = ev.kind() == java.nio.file.StandardWatchEventKinds.ENTRY_CREATE ? "created"
                                : ev.kind() == java.nio.file.StandardWatchEventKinds.ENTRY_DELETE ? "deleted" : "changed";
                        if (kind.equals("created") && known.contains(p)) kind = "changed";
                        if (kind.equals("deleted")) known.remove(p);
                        else known.add(p);
                        String before = pending.get(p);
                        if (before == null) pending.put(p, kind);
                        else if (before.equals("created") && kind.equals("changed")) pending.put(p, "created");
                        else if (before.equals("created") && kind.equals("deleted")) pending.remove(p);
                        else if (before.equals("deleted") && !kind.equals("deleted")) pending.put(p, "changed");
                        else pending.put(p, kind);
                        if (recursive && kind.equals("created") && Disk.isDirectory(p)) register(ws, p);
                    }
                    key.reset();
                }
            } catch (InterruptedException | java.nio.file.ClosedWatchServiceException ignored) {
                // stopped
            } catch (IOException ignored) {
                // a folder vanished while registering: keep what we have
            } finally {
                try {
                    ws.close();
                } catch (IOException ignored) {
                    // closing anyway
                }
            }
        });
        RTable handle = new RTable();
        handle.put("path", new RPath(target));
        handle.put("stop", new NativeFn("stop", x -> {
            if (on.compareAndSet(true, false)) {
                t.interrupt();
                in.keepAlive.decrementAndGet();
            }
            return null;
        }));
        return handle;
    }

    private static void register(java.nio.file.WatchService ws, Path dir) throws IOException {
        dir.register(ws, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE, java.nio.file.StandardWatchEventKinds.ENTRY_DELETE,
                java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY);
    }

    /**
     * sys.services: what a script's service blocks would install, without installing anything. read(file) gives
     * each service's settings; render(file, for: :linux) gives the files, by path. home: and command: make the
     * output the same on every machine (for tests and docs).
     */
    /** sys.state: the values a script keeps between runs (@persist), and snapshots of all its vars. */
    static RModule state(Interpreter in) {
        RModule m = new RModule("state", "values a script keeps between runs");
        m.fn("path", a -> new RPath(in.state().file()));
        m.fn("save", a -> {
            in.state().save();
            return new RPath(in.state().file());
        });
        m.fn("forget", a -> in.state().forget(a.size() > 0 ? Values.str(a.get(0)) : null));
        m.fn("clear", a -> in.state().forget(null));
        m.fn("snapshot", a -> {
            Path f = a.size() > 0 ? Fs.path(in, a.get(0)) : in.state().file().resolveSibling(in.state().file().getFileName().toString().replace(".json", "-snapshot.json"));
            in.state().snapshot(f);
            return new RPath(f);
        });
        m.fn("restore", a -> {
            Path f = a.size() > 0 ? Fs.path(in, a.get(0)) : in.state().file().resolveSibling(in.state().file().getFileName().toString().replace(".json", "-snapshot.json"));
            return in.state().restore(f);
        });
        return m;
    }

    static RModule services(Interpreter in) {
        RModule m = new RModule("services", "a script's service blocks as real services");
        m.fn("read", a -> {
            List<Object> out = new ArrayList<>();
            for (Services.Spec s : Services.read(Fs.path(in, a.get(0)), a.flag("system", false))) {
                RTable t = new RTable();
                t.put("name", s.name());
                t.put("unit", s.unitName());
                t.put("description", s.description());
                t.put("start", Sym.of(s.start().kind()));
                if (s.start().kind().equals("every")) t.put("every", Quantity.of(s.start().everyMs() / 1000, "sec"));
                if (s.start().at() != null) t.put("at", s.start().at());
                if (s.start().vendor() != null) t.put("usb", s.start().vendor() + (s.start().product() == null ? "" : ":" + s.start().product()));
                t.put("restart", Sym.of(s.restart()));
                t.put("system", s.system());
                out.add(t);
            }
            return out;
        });
        m.fn("render", a -> {
            Object f = a.arg(1, "for", null);
            String platform = f == null ? Services.platform() : f instanceof Sym sym ? sym.name : Values.str(f);
            Path file = Fs.path(in, a.get(0));
            Object home = a.named("home", null);
            Services.Places places = home == null ? Services.Places.forThisMachine()
                    : new Services.Places(Fs.path(in, home), Fs.path(in, home).resolve("AppData/Local"), "PC\\" + Fs.path(in, home).getFileName());
            Object cmd = a.named("command", null);
            List<String> command = cmd == null ? Services.defaultCommand(platform.equals("windows")) : new ArrayList<>();
            if (cmd != null) for (Object o : Methods.toList(in, cmd, "command")) command.add(Values.str(o));
            RTable out = new RTable();
            for (Services.Spec s : Services.read(file, a.flag("system", false))) {
                Object as = a.named("as", null); // show the script as if it lived here (for tests and docs)
                if (as != null) s = new Services.Spec(s.name(), s.description(), s.start(), s.restart(), s.network(), s.env(),
                        s.args(), s.system(), Path.of(Values.str(as)));
                for (Services.Out o : Services.render(s, platform, command, places)) out.set(o.path().toString().replace('\\', '/'), o.text());
            }
            return out;
        });
        return m;
    }

    static RModule fs(Interpreter in) {
        RModule m = new RModule("fs", "files and folders");
        m.fn("read", a -> Methods.member(in, new RPath(Fs.path(in, a.get(0))), "read", null) instanceof RCallable c ? c.call(in, CallArgs.of(in)) : null)
                .fn("read_lines", a -> pathCall(in, a, "read_lines"))
                .fn("read_json", a -> pathCall(in, a, "read_json"))
                .fn("write", a -> {
                    Fs.write(Fs.path(in, a.get(0)), Values.str(a.get(1)), false);
                    return true;
                })
                .fn("append", a -> {
                    Fs.write(Fs.path(in, a.get(0)), Values.str(a.get(1)), true);
                    return true;
                })
                .fn("write_json", a -> {
                    Fs.write(Fs.path(in, a.get(0)), Json.stringify(a.get(1), true) + "\n", false);
                    return true;
                })
                .fn("exists", a -> Disk.exists(Fs.path(in, a.get(0))))
                .fn("is_dir", a -> Disk.isDirectory(Fs.path(in, a.get(0))))
                .fn("is_file", a -> Disk.isRegularFile(Fs.path(in, a.get(0))))
                .fn("mkdir", a -> pathCall(in, a, "mkdir"))
                .fn("list", a -> Fs.list(Fs.path(in, a.get(0, "."))))
                .fn("glob", a -> a.size() == 1 ? Fs.glob(in.cwd, a.str(0)) : Fs.glob(Fs.path(in, a.get(1)), a.str(0)))
                .fn("walk", a -> Fs.walk(Fs.path(in, a.get(0, "."))))
                .fn("delete", a -> Fs.delete(Fs.path(in, a.get(0)), a.flag("recursive", false)))
                .fn("copy", a -> {
                    try {
                        Path to = Fs.path(in, a.get(1));
                        if (to.getParent() != null) Disk.createDirectories(to.getParent());
                        Disk.copy(Fs.path(in, a.get(0)), to, StandardCopyOption.REPLACE_EXISTING);
                        return new RPath(to);
                    } catch (IOException e) {
                        throw RbisException.of("IOError", "Copy failed: " + e.getMessage());
                    }
                })
                .fn("move", a -> {
                    try {
                        Path to = Fs.path(in, a.get(1));
                        if (to.getParent() != null) Disk.createDirectories(to.getParent());
                        Disk.move(Fs.path(in, a.get(0)), to, StandardCopyOption.REPLACE_EXISTING);
                        return new RPath(to);
                    } catch (IOException e) {
                        throw RbisException.of("IOError", "Move failed: " + e.getMessage());
                    }
                })
                .fn("watch", a -> watch(in, a))
                .fn("size", a -> pathCall(in, a, "size"))
                .fn("sha256", a -> Fs.sha256(Fs.path(in, a.get(0))))
                .fn("home", a -> RPath.of("~"))
                .fn("temp", a -> {
                    try {
                        return new RPath(a.flag("dir", false) ? Disk.createTempDirectory("rbis") : Disk.createTempFile("rbis", a.str(0, "suffix", "")));
                    } catch (IOException e) {
                        throw RbisException.of("IOError", e.getMessage());
                    }
                })
                .fn("cwd", a -> new RPath(in.cwd))
                .fn("open", a -> FileHandle.open(in, Fs.path(in, a.get(0)), a.str(1, "mode", "r")));
        return m;
    }

    private static Object pathCall(Interpreter in, CallArgs a, String method) {
        Object f = Methods.member(in, new RPath(Fs.path(in, a.get(0))), method, null);
        return ((RCallable) f).call(in, new CallArgs(in, new ArrayList<>(a.pos.subList(1, a.size())), a.named, null));
    }

    // ============================================================================================== json

    static RModule json(Interpreter in) {
        RModule m = new RModule("json", "JSON text to tables and back");
        m.fn("parse", a -> Json.parse(a.str(0)))
                .fn("stringify", a -> Json.stringify(a.get(0), a.flag("pretty", false)))
                .fn("read", a -> Json.parse(Disk.exists(Fs.path(in, a.get(0))) ? readString(Fs.path(in, a.get(0))) : missing(Fs.path(in, a.get(0)))))
                .fn("write", a -> {
                    Fs.write(Fs.path(in, a.get(0)), Json.stringify(a.get(1), a.flag("pretty", true)) + "\n", false);
                    return true;
                });
        m.members.put("to_string", m.members.get("stringify"));
        m.members.put("dump", m.members.get("stringify"));
        m.members.put("load", m.members.get("parse"));
        return m;
    }

    private static String missing(Path p) {
        throw RbisException.of("FileNotFound", "No such file: " + p);
    }

    static String readString(Path p) {
        try {
            return Disk.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw RbisException.of("IOError", "Can't read " + p + ": " + e.getMessage());
        }
    }

    // ============================================================================================== http

    private static HttpClient client;

    static synchronized HttpClient client() {
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NORMAL).build();
        }
        return client;
    }

    static RModule http(Interpreter in) {
        RModule m = new RModule("http", "web requests");
        m.fn("get", a -> request(in, "GET", a.str(0), null, a))
                .fn("post", a -> {
                    Object body = a.arg(1, "body", null);
                    if (a.has("json")) body = Json.stringify(a.named("json", null), false);
                    return request(in, "POST", a.str(0), body == null ? "" : Values.str(body), a);
                })
                .fn("put", a -> request(in, "PUT", a.str(0), Values.str(a.arg(1, "body", "")), a))
                .fn("delete", a -> request(in, "DELETE", a.str(0), null, a))
                .fn("download", a -> {
                    String url = a.str(0);
                    Path to = Fs.path(in, a.get(1));
                    Caps.net(URI.create(url));
                    return Gil.blocking(() -> {
                        try {
                            if (to.getParent() != null) Disk.createDirectories(to.getParent());
                            Path tmp = to.resolveSibling(to.getFileName() + ".part");
                            HttpResponse<Path> res = client().send(HttpRequest.newBuilder(URI.create(url))
                                    .header("User-Agent", "rbis/" + Version.VERSION).timeout(Duration.ofMinutes(10)).build(),
                                    HttpResponse.BodyHandlers.ofFile(tmp));
                            if (res.statusCode() / 100 != 2) {
                                Disk.deleteIfExists(tmp);
                                throw RbisException.of("HttpError", url + " answered " + res.statusCode()).error.with("status", (long) res.statusCode()).raise();
                            }
                            Disk.move(tmp, to, StandardCopyOption.REPLACE_EXISTING);
                            return new RPath(to);
                        } catch (IOException e) {
                            throw RbisException.of("HttpError", "Download failed: " + e.getMessage());
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw RbisException.of("TimeoutError", "Download interrupted.");
                        }
                    });
                });
        return m;
    }

    static Object request(Interpreter in, String method, String url, String body, CallArgs a) {
        URI uri;
        try {
            uri = URI.create(url);
            if (uri.getScheme() == null || !(uri.getScheme().equals("http") || uri.getScheme().equals("https"))) {
                throw new IllegalArgumentException("only http and https");
            }
        } catch (IllegalArgumentException e) {
            throw RbisException.value("Not a web address: " + url);
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(a.has("timeout") ? Interpreter.toMillis(a.named("timeout", 30L)) : 30_000))
                .header("User-Agent", "rbis/" + Version.VERSION);
        if (a.named("headers", null) instanceof RTable h) for (var e : h.map.entrySet()) b.header(Values.str(e.getKey()), Values.str(e.getValue()));
        if (a.has("json")) b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        Caps.net(b.build().uri());
        return Gil.blocking(() -> {
            try {
                HttpResponse<String> res = client().send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                RTable r = new RTable();
                r.put("status", (long) res.statusCode());
                r.put("ok", res.statusCode() / 100 == 2);
                r.put("body", res.body());
                r.put("url", res.uri().toString());
                RTable headers = new RTable();
                res.headers().map().forEach((k, v) -> headers.map.put(k, String.join(", ", v)));
                r.put("headers", headers);
                String text = res.body();
                r.put("json", new NativeFn("json", x -> Json.parse(text)));
                if (a.flag("check", false) && res.statusCode() / 100 != 2) {
                    throw RbisException.of("HttpError", url + " answered " + res.statusCode()).error.with("status", (long) res.statusCode()).raise();
                }
                return r;
            } catch (IOException e) {
                throw RbisException.of("HttpError", "Couldn't reach " + uri.getHost() + ": " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Request interrupted.");
            }
        });
    }

    // ============================================================================================== events & net

    static RModule events(Interpreter in) {
        RModule m = new RModule("events", "named events between scripts, and from the system");
        m.fn("send", a -> in.events.send(sym(a.get(0)), new ArrayList<>(a.pos.subList(1, a.size()))))
                .fn("on", a -> in.events.listen(sym(a.get(0)), a.fnArg(1)))
                .fn("wait", a -> {
                    String name = sym(a.get(0));
                    java.util.concurrent.SynchronousQueue<Object[]> got = new java.util.concurrent.SynchronousQueue<>();
                    NativeFn stop = in.events.listen(name, new NativeFn("wait", x -> {
                        got.offer(new Object[]{x.pos.isEmpty() ? Boolean.TRUE : x.pos.get(0)});
                        return null;
                    }));
                    long ms = a.has("timeout") ? Interpreter.toMillis(a.named("timeout", 0L)) : Long.MAX_VALUE;
                    try {
                        Object[] r = Gil.blocking(() -> {
                            try {
                                return got.poll(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return null;
                            }
                        });
                        return r == null ? null : r[0];
                    } finally {
                        stop.fn().call(CallArgs.of(in));
                    }
                })
                .fn("names", a -> in.events.names())
                .val("system", new ArrayList<Object>(Events.SYSTEM));
        return m;
    }

    private static String sym(Object v) {
        return v instanceof Sym s ? s.name : Values.str(v);
    }

    /** sys.caps: what this code may do here. */
    static RModule capsModule(Interpreter in) {
        RModule m = new RModule("caps", "what this code may touch (rbis --sandbox, with caps(...) { })");
        m.fn("limited", a -> Caps.limited());
        m.fn("can", a -> { // sys.caps.can(:write, p"/tmp/x"), sys.caps.can(:run, "git"), sys.caps.can(:net, "etworks.xyz")
            String kind = a.get(0) instanceof Sym s ? s.name : Values.str(a.get(0));
            Object what = a.get(1);
            try {
                switch (kind) {
                    case "read" -> Caps.read(Fs.path(in, what));
                    case "write" -> Caps.write(Fs.path(in, what));
                    case "run" -> Caps.run(Values.str(what));
                    case "net" -> Caps.net(URI.create(Values.str(what).contains("://") ? Values.str(what) : "https://" + Values.str(what)));
                    case "env" -> Caps.env(Values.str(what));
                    default -> throw RbisException.of("ValueError", "sys.caps.can() knows :read, :write, :run, :net and :env, not :" + kind + ".");
                }
                return true;
            } catch (RbisException e) {
                if (e.error.isA("CapabilityError")) return false;
                throw e;
            }
        });
        m.fn("describe", a -> {
            List<Object> out = new ArrayList<>();
            for (Caps.Set s : Caps.all()) out.add(s.origin() + ": " + s);
            return out;
        });
        return m;
    }

    /** ui.build #[...] / ui.render #[...]: the view-pieces dialect in src/main/resources/rbis/ui.rbis. */
    static RModule ui(Interpreter in) {
        RModule m = new RModule("ui", "view pieces from a #[ ] block: title, text, button, toggle, progress, row, column");
        m.fn("build", a -> in.builtinDialect("ui.rbis", "UiDialect", "ui.build").call(in, a));
        m.fn("render", a -> {
            Object view = in.builtinDialect("ui.rbis", "UiDialect", "ui.build").call(in, a);
            return in.call(in.globals.find("render").value, view);
        });
        m.fn("phrases", a -> in.builtinDialect("ui.rbis", "UiDialect", "ui.build").member(in, "phrases") instanceof RCallable c
                ? c.call(in, a) : null);
        return m;
    }

    static RModule net(Interpreter in) {
        RModule m = new RModule("net", "network links");
        m.fn("online", a -> Events.networkUp())
                .fn("rules", a -> in.builtinDialect("net_rules.rbis", "NetRules", "net.rules").call(in, a)) // net.rules #[allow 22 from lan]
                .fn("wait_for_link", a -> {
                    long ms = a.has("timeout") || a.size() > 0 ? Interpreter.toMillis(a.arg(0, "timeout", 30L)) : 30_000;
                    long end = System.currentTimeMillis() + ms;
                    while (System.currentTimeMillis() < end) {
                        if (Events.networkUp()) return true;
                        Gil.sleep(250);
                    }
                    return Events.networkUp();
                })
                .fn("interfaces", a -> {
                    List<Object> out = new ArrayList<>();
                    try {
                        for (var ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                            RTable t = new RTable();
                            t.put("name", ni.getName());
                            t.put("up", ni.isUp());
                            t.put("loopback", ni.isLoopback());
                            List<Object> addrs = new ArrayList<>();
                            for (var ad : java.util.Collections.list(ni.getInetAddresses())) addrs.add(ad.getHostAddress().replaceFirst("%.*$", ""));
                            t.put("addresses", addrs);
                            out.add(t);
                        }
                    } catch (java.net.SocketException e) {
                        throw RbisException.of("IOError", "Can't list network interfaces: " + e.getMessage());
                    }
                    return out;
                })
                .fn("local_ip", a -> {
                    try {
                        for (var ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                            if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                            for (var ad : java.util.Collections.list(ni.getInetAddresses())) {
                                if (ad instanceof java.net.Inet4Address) return ad.getHostAddress();
                            }
                        }
                    } catch (java.net.SocketException ignored) {
                        // no interfaces to read
                    }
                    return null;
                });
        return m;
    }

    // ============================================================================================== time & math

    static RModule time(Interpreter in) {
        RModule m = new RModule("time", "clocks, dates and timing");
        m.fn("now", a -> ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .fn("ms", a -> System.currentTimeMillis())
                .fn("stamp", a -> Instant.now().getEpochSecond())
                .fn("today", a -> LocalDate.now().toString())
                .fn("format", a -> {
                    ZonedDateTime t = a.size() > 1 ? Instant.ofEpochMilli(a.integer(1)).atZone(ZoneId.systemDefault()) : ZonedDateTime.now();
                    try {
                        return t.format(DateTimeFormatter.ofPattern(a.str(0), Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        throw RbisException.value("Bad time format \"" + a.str(0) + "\": " + e.getMessage());
                    }
                })
                .fn("since", a -> new Quantity(System.currentTimeMillis() - a.integer(0), "ms", true))
                .fn("sleep", a -> {
                    Gil.sleep(Interpreter.toMillis(a.get(0)));
                    return null;
                })
                .fn("measure", a -> {
                    long t0 = System.nanoTime();
                    in.call(a.fnArg(0));
                    return new Quantity((System.nanoTime() - t0) / 1e6, "ms", false);
                })
                .fn("weekday", a -> LocalDate.now().getDayOfWeek().toString().toLowerCase(Locale.ROOT))
                .fn("hour", a -> (long) ZonedDateTime.now().getHour());
        return m;
    }

    static RModule math(Interpreter in) {
        RModule m = new RModule("math", "numbers");
        m.val("pi", Math.PI).val("e", Math.E).val("tau", 2 * Math.PI)
                .val("inf", Double.POSITIVE_INFINITY).val("nan", Double.NaN)
                .fn("sqrt", a -> Math.sqrt(a.number(0)))
                .fn("pow", a -> Ops.binary(in, "**", a.get(0), a.get(1)))
                .fn("floor", a -> (long) Math.floor(a.number(0)))
                .fn("ceil", a -> (long) Math.ceil(a.number(0)))
                .fn("round", a -> Math.round(a.number(0)))
                .fn("abs", a -> a.get(0) instanceof Long l ? (Object) Math.abs(l) : (Object) Math.abs(a.number(0)))
                .fn("min", a -> a.number(0) <= a.number(1) ? a.get(0) : a.get(1))
                .fn("max", a -> a.number(0) >= a.number(1) ? a.get(0) : a.get(1))
                .fn("clamp", a -> Values.compare(a.get(0), a.get(1)) < 0 ? a.get(1) : Values.compare(a.get(0), a.get(2)) > 0 ? a.get(2) : a.get(0))
                .fn("sin", a -> Math.sin(a.number(0)))
                .fn("cos", a -> Math.cos(a.number(0)))
                .fn("tan", a -> Math.tan(a.number(0)))
                .fn("atan2", a -> Math.atan2(a.number(0), a.number(1)))
                .fn("hypot", a -> Math.hypot(a.number(0), a.number(1)))
                .fn("log", a -> a.size() > 1 ? Math.log(a.number(0)) / Math.log(a.number(1)) : Math.log(a.number(0)))
                .fn("log10", a -> Math.log10(a.number(0)))
                .fn("exp", a -> Math.exp(a.number(0)))
                .fn("random", a -> ThreadLocalRandom.current().nextDouble())
                .fn("rand_int", a -> ThreadLocalRandom.current().nextLong(a.integer(0), a.integer(1) + 1))
                .fn("lerp", a -> a.number(0) + (a.number(1) - a.number(0)) * a.number(2));
        return m;
    }

    // ============================================================================================== term

    static RModule term(Interpreter in) {
        RModule m = new RModule("term", "the terminal: questions, menus and progress bars");
        m.fn("input", a -> Builtins.readLine(in, a.str(0, "prompt", "")))
                .fn("confirm", a -> {
                    boolean def = a.flag("default", true);
                    if (a.flag("yes", false) || "1".equals(in.getenv("RBIS_YES"))) return true;
                    String ans = Builtins.readLine(in, in.colour("#e7a3ad", "? ") + a.str(0) + (def ? " [Y/n] " : " [y/N] "));
                    if (ans == null || ans.isBlank()) return def;
                    return ans.strip().toLowerCase(Locale.ROOT).startsWith("y");
                })
                .fn("choose", a -> {
                    List<Object> options = a.list(1);
                    if (options.isEmpty()) throw RbisException.value("choose() needs at least one option.");
                    in.out.println(in.colour("#e7a3ad", "? ") + a.str(0));
                    for (int i = 0; i < options.size(); i++) {
                        in.out.println("  " + in.colour("#f0a359", String.valueOf(i + 1)) + ") " + Values.str(options.get(i)));
                    }
                    while (true) {
                        String ans = Builtins.readLine(in, "  pick 1-" + options.size() + ": ");
                        if (ans == null) return a.named("default", options.get(0));
                        try {
                            int n = Integer.parseInt(ans.strip());
                            if (n >= 1 && n <= options.size()) return options.get(n - 1);
                        } catch (NumberFormatException ignored) {
                            for (Object o : options) if (Values.str(o).equalsIgnoreCase(ans.strip())) return o;
                        }
                    }
                })
                .fn("password", a -> {
                    var console = System.console();
                    if (console == null) return Builtins.readLine(in, a.str(0, "prompt", "Password: "));
                    char[] pw = Gil.blocking(() -> console.readPassword("%s", a.str(0, "prompt", "Password: ")));
                    return pw == null ? null : new String(pw);
                })
                .fn("clear", a -> {
                    if (in.color) in.out.print("\u001b[2J\u001b[H");
                    return null;
                })
                .fn("width", a -> {
                    String cols = System.getenv("COLUMNS");
                    try {
                        return cols == null ? 80L : Long.parseLong(cols.strip());
                    } catch (NumberFormatException e) {
                        return 80L;
                    }
                })
                .fn("bold", a -> in.color ? "\u001b[1m" + Values.str(a.get(0)) + "\u001b[22m" : Values.str(a.get(0)))
                .fn("dim", a -> in.color ? "\u001b[2m" + Values.str(a.get(0)) + "\u001b[22m" : Values.str(a.get(0)))
                .fn("italic", a -> in.color ? "\u001b[3m" + Values.str(a.get(0)) + "\u001b[23m" : Values.str(a.get(0)))
                .fn("underline", a -> in.color ? "\u001b[4m" + Values.str(a.get(0)) + "\u001b[24m" : Values.str(a.get(0)))
                .fn("progress", a -> Progress.create(in, a.integer(0), a.str(1, "label", "")))
                .val("color", in.color);
        return m;
    }
}
