package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.Version;
import xyz.etworks.rbiscript.runtime.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** RBIndustries modules: rose (E_DX Rose colours), crate (.rbicrate), weather (EDX Live Weather) and baafetch. */
final class RbiLib {

    private RbiLib() {
    }

    // ============================================================================================== rose

    /** E_DX Rose 1.0.6, from Edx-X11/E_DX-Rose palette.json. */
    static final Map<String, String> PALETTE = new LinkedHashMap<>();

    static {
        String[][] p = {
                {"night0", "#0f080c"}, {"night1", "#160c12"}, {"night2", "#24131b"}, {"night3", "#331a26"}, {"night4", "#4a2735"},
                {"petal0", "#9e8c99"}, {"petal1", "#b9a0a7"}, {"petal2", "#f1dfe3"}, {"petal3", "#fff4f6"},
                {"bloom0", "#c46b78"}, {"bloom1", "#e7a3ad"}, {"bloom2", "#f3c1c9"},
                {"storm", "#c45478"}, {"red", "#ec7a98"}, {"amber", "#f0a359"}, {"green", "#8fd6a5"}, {"cyan", "#78c2c0"},
                {"blue", "#6694d9"}, {"sky", "#8cb0e8"}, {"lilac", "#b9a0f0"}, {"dusk", "#8c6bc7"}, {"snow", "#e0e6f5"}};
        for (String[] c : p) PALETTE.put(c[0], c[1]);
    }

    /** Friendly names for the colours scripts reach for most. */
    static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("pink", "bloom1"), Map.entry("rose", "bloom1"), Map.entry("blush", "bloom2"), Map.entry("deep", "bloom0"),
            Map.entry("gold", "amber"), Map.entry("orange", "amber"), Map.entry("text", "petal2"), Map.entry("bright", "petal3"),
            Map.entry("dim", "petal1"), Map.entry("fog", "petal0"), Map.entry("muted", "petal0"), Map.entry("purple", "dusk"),
            Map.entry("error", "red"), Map.entry("warn", "amber"), Map.entry("ok", "green"), Map.entry("success", "green"),
            Map.entry("info", "sky"), Map.entry("accent", "bloom1"), Map.entry("thunder", "red"), Map.entry("sunset", "amber"),
            Map.entry("clear", "green"), Map.entry("mist", "cyan"), Map.entry("rain", "blue"), Map.entry("border", "night4"),
            Map.entry("bg", "night1"), Map.entry("panel", "night2"));

    static String hex(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        String h = PALETTE.get(ALIASES.getOrDefault(key, key));
        if (h == null && key.startsWith("#") && key.length() == 7) return key;
        if (h == null) {
            throw RbisException.value("E_DX Rose has no colour called '" + name + "'.").error
                    .hint("Try pink, blush, gold, green, sky, lilac, red, dim, or one of " + String.join(", ", PALETTE.keySet())).raise();
        }
        return h;
    }

    static RModule rose(Interpreter in) {
        RModule m = new RModule("rose", "E_DX Rose colours for terminal text");
        for (String name : PALETTE.keySet()) m.fn(name, a -> in.colour(PALETTE.get(name), join(a)));
        for (var e : ALIASES.entrySet()) {
            if (!m.members.containsKey(e.getKey())) m.fn(e.getKey(), a -> in.colour(PALETTE.get(e.getValue()), join(a)));
        }
        RTable palette = new RTable();
        for (var e : PALETTE.entrySet()) palette.map.put(e.getKey(), e.getValue());
        m.val("palette", palette)
                .val("version", "1.0.6")
                .fn("hex", a -> hex(a.str(0)))
                .fn("color", a -> in.colour(hex(Values.str(a.get(0))), Values.str(a.get(1))))
                .fn("bg", a -> {
                    String h = hex(Values.str(a.get(0)));
                    if (!in.color) return Values.str(a.get(1));
                    int r = Integer.parseInt(h.substring(1, 3), 16), g = Integer.parseInt(h.substring(3, 5), 16), b = Integer.parseInt(h.substring(5, 7), 16);
                    return "\u001b[48;2;" + r + ";" + g + ";" + b + "m" + Values.str(a.get(1)) + "\u001b[0m";
                })
                .fn("bold", a -> in.color ? "\u001b[1m" + join(a) + "\u001b[22m" : join(a))
                .fn("strip", a -> a.str(0).replaceAll("\u001b\\[[0-9;]*m", ""))
                .fn("enabled", a -> in.color)
                .fn("banner", a -> {
                    String text = join(a);
                    int w = text.codePointCount(0, text.length()) + 4;
                    String border = PALETTE.get("night4");
                    return in.colour(border, "╭" + "─".repeat(w) + "╮") + "\n" + in.colour(border, "│  ") + in.colour(PALETTE.get("bloom1"), text)
                            + in.colour(border, "  │") + "\n" + in.colour(border, "╰" + "─".repeat(w) + "╯");
                })
                .fn("gradient", a -> {
                    String text = a.str(0);
                    String from = hex(a.str(1, "from", "bloom1")), to = hex(a.str(2, "to", "lilac"));
                    if (!in.color) return text;
                    int[] f = rgb(from), t = rgb(to);
                    StringBuilder sb = new StringBuilder();
                    int n = text.codePointCount(0, text.length());
                    int i = 0;
                    for (int cp : text.codePoints().toArray()) {
                        double k = n <= 1 ? 0 : (double) i++ / (n - 1);
                        sb.append(String.format("\u001b[38;2;%d;%d;%dm", (int) (f[0] + (t[0] - f[0]) * k), (int) (f[1] + (t[1] - f[1]) * k),
                                (int) (f[2] + (t[2] - f[2]) * k))).appendCodePoint(cp);
                    }
                    return sb.append("\u001b[0m").toString();
                });
        return m;
    }

    private static int[] rgb(String h) {
        return new int[]{Integer.parseInt(h.substring(1, 3), 16), Integer.parseInt(h.substring(3, 5), 16), Integer.parseInt(h.substring(5, 7), 16)};
    }

    private static String join(CallArgs a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(Values.str(a.get(i)));
        }
        return sb.toString();
    }

    // ============================================================================================== crate

    static final String MEDIA_TYPE = "application/x-rbicrate";
    static final String LEGACY_TYPE = "application/vnd.rbi.crate";
    static final long MAX_TOTAL = 8L << 30;   // 8 GB unpacked
    static final int MAX_ENTRIES = 200_000;

    static RModule crate(Interpreter in) {
        RModule m = new RModule("crate", ".rbicrate archives (spec v1.0): pack, verify and unpack");
        m.fn("pack", a -> pack(in, Fs.path(in, a.get(0)), Fs.path(in, a.get(1)), a))
                .fn("verify", a -> verify(Fs.path(in, a.get(0))))
                .fn("info", a -> {
                    RTable report = verify(Fs.path(in, a.get(0)));
                    return report.get("manifest");
                })
                .fn("list", a -> {
                    RTable report = verify(Fs.path(in, a.get(0)));
                    return report.get("files");
                })
                .fn("unpack", a -> unpack(in, Fs.path(in, a.get(0)), Fs.path(in, a.get(1)), a.flag("force", false)))
                .val("kinds", new ArrayList<Object>(List.of("generic", "quill-doc", "project-archive", "mc-backup", "rice-pack", "vrc-bundle")))
                .val("spec", "1.0");
        return m;
    }

    private static Object pack(Interpreter in, Path src, Path out, CallArgs a) {
        if (!Disk.isDirectory(src)) throw RbisException.of("CrateError", "Can't pack " + src + ": it isn't a folder.");
        String kind = a.str(-1, "kind", "generic");
        if (!List.of("generic", "quill-doc", "project-archive", "mc-backup", "rice-pack", "vrc-bundle").contains(kind)) {
            throw RbisException.value("Unknown crate kind '" + kind + "'.");
        }
        if (!out.getFileName().toString().endsWith(".rbicrate")) out = out.resolveSibling(out.getFileName() + ".rbicrate");
        Path target = out.toAbsolutePath();
        List<Path> files = new ArrayList<>();
        try {
            Disk.walkFileTree(src, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && !f.toAbsolutePath().equals(target)) files.add(f);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw RbisException.of("CrateError", "Can't read " + src + ": " + e.getMessage());
        }
        files.sort((x, y) -> src.relativize(x).toString().replace('\\', '/').compareTo(src.relativize(y).toString().replace('\\', '/')));
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        List<Object> entries = new ArrayList<>();
        try {
            if (out.getParent() != null) Disk.createDirectories(out.getParent());
            // hash first so the manifest can be written second, as the layout requires
            for (Path f : files) {
                RTable e = new RTable();
                e.put("path", "files/" + src.relativize(f).toString().replace('\\', '/'));
                e.put("size", Disk.size(f));
                e.put("sha256", Fs.sha256(f));
                e.put("mtime", Disk.getLastModifiedTime(f).toInstant().truncatedTo(ChronoUnit.SECONDS).toString());
                String mt = Disk.probeContentType(f);
                if (mt != null) e.put("mediaType", mt);
                entries.add(e);
            }
            RTable manifest = new RTable();
            manifest.put("specVersion", "1.0");
            manifest.put("kind", kind);
            manifest.put("id", UUID.randomUUID().toString());
            manifest.put("name", a.str(-1, "name", src.getFileName() == null ? "crate" : src.getFileName().toString()));
            if (a.has("description")) manifest.put("description", Values.str(a.named("description", "")));
            manifest.put("created", now);
            RTable by = new RTable();
            by.put("tool", "RBIScript");
            by.put("version", Version.VERSION);
            if (a.has("author")) by.put("author", Values.str(a.named("author", "")));
            manifest.put("createdBy", by);
            if (a.named("tags", null) instanceof List<?> tags) manifest.put("tags", new ArrayList<>(tags));
            if (a.named("meta", null) instanceof RTable meta) manifest.put("meta", meta);
            manifest.put("entries", entries);
            try (OutputStream raw = Disk.newOutputStream(tmp); ZipOutputStream zip = new ZipOutputStream(raw, StandardCharsets.UTF_8)) {
                byte[] mime = MEDIA_TYPE.getBytes(StandardCharsets.US_ASCII);
                ZipEntry me = new ZipEntry("mimetype");
                me.setMethod(ZipEntry.STORED);
                me.setSize(mime.length);
                me.setCompressedSize(mime.length);
                CRC32 crc = new CRC32();
                crc.update(mime);
                me.setCrc(crc.getValue());
                me.setTime(Instant.parse("2020-01-01T00:00:00Z").toEpochMilli());
                zip.putNextEntry(me);
                zip.write(mime);
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry("rbi-crate.json"));
                zip.write((Json.stringify(manifest, true) + "\n").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                for (int i = 0; i < files.size(); i++) {
                    ZipEntry ze = new ZipEntry((String) ((RTable) entries.get(i)).get("path"));
                    ze.setTime(Math.max(Instant.parse("1980-01-02T00:00:00Z").toEpochMilli(), Disk.getLastModifiedTime(files.get(i)).toMillis()));
                    zip.putNextEntry(ze);
                    Disk.copy(files.get(i), zip);
                    zip.closeEntry();
                }
            }
            RTable check = verify(tmp);
            if (!Values.truthy(check.get("ok"))) {
                Disk.deleteIfExists(tmp);
                throw RbisException.of("CrateError", "The new crate didn't verify: " + check.get("problems"));
            }
            try {
                Disk.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Disk.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Disk.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // nothing more to clean up
            }
            throw RbisException.of("CrateError", "Packing failed: " + e.getMessage());
        }
        return new RPath(out);
    }

    /** Reads a crate fully and checks it against the spec's verification rules. */
    static RTable verify(Path crate) {
        List<Object> problems = new ArrayList<>();
        Map<String, String[]> actual = new LinkedHashMap<>(); // path -> {sha256, size}
        Object manifest = null;
        boolean legacy = false;
        try (InputStream raw = Disk.newInputStream(crate)) {
            byte[] head = raw.readNBytes(60);
            String sig = new String(head, StandardCharsets.ISO_8859_1);
            if (sig.length() < 60 || !sig.startsWith("PK\u0003\u0004") || !sig.substring(30).startsWith("mimetype" + MEDIA_TYPE)) {
                if (sig.length() >= 30 && sig.substring(30).startsWith("mimetype" + LEGACY_TYPE)) legacy = true;
                else problems.add("HEADER: the first entry isn't a stored 'mimetype' of " + MEDIA_TYPE);
            }
        } catch (IOException e) {
            throw RbisException.of("CrateError", "Can't open " + crate + ": " + e.getMessage());
        }
        long total = 0;
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(Disk.newInputStream(crate), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) throw RbisException.of("CrateError", "Too many entries (over " + MAX_ENTRIES + ").");
                String name = e.getName();
                if (!safePath(name)) {
                    problems.add("UNSAFE_PATH: " + name);
                    continue;
                }
                if (e.isDirectory()) continue;
                if (name.equals("rbi-crate.json")) {
                    byte[] bytes = zip.readNBytes(16 << 20);
                    try {
                        manifest = Json.parse(new String(bytes, StandardCharsets.UTF_8));
                    } catch (RbisException je) {
                        problems.add("MANIFEST: " + je.getMessage());
                    }
                    continue;
                }
                if (!name.startsWith("files/")) continue;
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long size = 0;
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = zip.read(buf)) > 0) {
                    md.update(buf, 0, n);
                    size += n;
                    total += n;
                    if (total > MAX_TOTAL) throw RbisException.of("CrateError", "Unpacked size is over the 8 GB safety limit.");
                }
                actual.put(name, new String[]{HexFormat.of().formatHex(md.digest()), String.valueOf(size)});
            }
        } catch (IOException | java.security.NoSuchAlgorithmException ex) {
            throw RbisException.of("CrateError", "Can't read " + crate + ": " + ex.getMessage());
        }
        List<Object> files = new ArrayList<>();
        if (!(manifest instanceof RTable mt)) {
            if (manifest == null) problems.add("MANIFEST: rbi-crate.json is missing");
            manifest = new RTable();
        } else {
            Object list = legacy || mt.has("files") && !mt.has("entries") ? mt.get("files") : mt.get("entries");
            if (!legacy && !"1.0".equals(mt.get("specVersion")) && mt.has("specVersion")) problems.add("MANIFEST: unknown specVersion " + mt.get("specVersion"));
            if (mt.has("format") && !mt.has("specVersion")) legacy = true;
            for (String req : legacy ? List.<String>of() : List.of("specVersion", "kind", "id", "name", "created", "entries")) {
                if (!mt.has(req)) problems.add("MANIFEST: missing " + req);
            }
            java.util.Set<String> listed = new java.util.HashSet<>();
            if (list instanceof List<?> l) {
                for (Object o : l) {
                    if (!(o instanceof RTable en)) continue;
                    String p = Values.str(en.get("path"));
                    if (legacy && !p.startsWith("files/")) p = "files/" + p;
                    listed.add(p);
                    String[] got = actual.get(p);
                    Object want = en.get("sha256");
                    Object wantSize = en.has("size") ? en.get("size") : en.get("bytes");
                    RTable f = new RTable();
                    f.put("path", p.substring(6));
                    f.put("size", got == null ? wantSize : Long.parseLong(got[1]));
                    f.put("sha256", want);
                    if (got == null) {
                        problems.add("MISSING_ENTRY: " + p);
                        f.put("status", "missing");
                    } else if (!got[0].equals(Values.str(want))) {
                        problems.add("HASH_MISMATCH: " + p);
                        f.put("status", "changed");
                    } else if (wantSize != null && !String.valueOf(wantSize).equals(got[1])) {
                        problems.add("SIZE_MISMATCH: " + p);
                        f.put("status", "changed");
                    } else {
                        f.put("status", "ok");
                    }
                    files.add(f);
                }
            }
            for (String p : actual.keySet()) if (!listed.contains(p)) problems.add("UNTRACKED_ENTRY: " + p);
        }
        RTable r = new RTable();
        r.put("ok", problems.isEmpty());
        r.put("problems", problems);
        r.put("files", files);
        r.put("manifest", manifest);
        r.put("legacy", legacy);
        r.put("path", new RPath(crate));
        return r;
    }

    private static boolean safePath(String name) {
        if (name.startsWith("/") || name.startsWith("\\") || name.matches("^[A-Za-z]:.*")) return false;
        for (String part : name.replace('\\', '/').split("/")) if (part.equals("..")) return false;
        return true;
    }

    private static Object unpack(Interpreter in, Path crate, Path dest, boolean force) {
        RTable report = verify(crate);
        if (!Values.truthy(report.get("ok")) && !force) {
            throw RbisException.of("CrateError", "The crate didn't verify, so nothing was unpacked: " + report.get("problems")).error
                    .with("report", report).hint("Pass force: true to unpack anyway (not recommended).").raise();
        }
        Path root = dest.toAbsolutePath().normalize();
        int written = 0;
        try (ZipInputStream zip = new ZipInputStream(Disk.newInputStream(crate), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory() || !e.getName().startsWith("files/") || !safePath(e.getName())) continue;
                Path out = root.resolve(e.getName().substring(6)).normalize();
                if (!out.startsWith(root)) continue;
                Disk.createDirectories(out.getParent());
                Disk.copy(zip, out, StandardCopyOption.REPLACE_EXISTING);
                written++;
            }
        } catch (IOException ex) {
            throw RbisException.of("CrateError", "Unpacking failed: " + ex.getMessage());
        }
        report.put("unpacked", (long) written);
        report.put("to", new RPath(root));
        return report;
    }

    // ============================================================================================== weather

    static final String PLACES = "https://edx-x11.github.io/E_DX-s-weather-script/weather.json";
    static final String HERE = "https://edx-weather.m-simpson-unix.workers.dev/";

    static RModule weather(Interpreter in) {
        RModule m = new RModule("weather", "live weather from EDX Live Weather (same data as the weather board and rbi weather)");
        m.fn("places", a -> {
            List<Object> out = new ArrayList<>();
            for (Object p : places(fetch(PLACES))) out.add(((RTable) p).get("name"));
            return out;
        }).fn("now", a -> {
            List<Object> all = places(fetch(PLACES));
            if (a.size() == 0 && !a.has("place")) return all.get(nearest(all));
            return find(all, a.str(0, "place", ""));
        }).fn("here", a -> {
            List<Object> p = places(fetch(HERE));
            return p.get(0);
        }).fn("all", a -> places(fetch(PLACES)))
                .fn("show", a -> {
                    List<Object> all = places(fetch(PLACES));
                    RTable p = (RTable) (a.size() == 0 ? all.get(nearest(all)) : find(all, a.str(0)));
                    String text = card(in, p, a.flag("fahrenheit", false));
                    in.out.println(text);
                    return p;
                })
                .val("source", PLACES);
        return m;
    }

    private static String fetch(String url) {
        Caps.net(URI.create(url));
        return Gil.blocking(() -> {
            try {
                HttpResponse<String> res = Modules.client().send(HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(15)).header("User-Agent", "rbis/" + Version.VERSION)
                        .header("Accept", "application/json").build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (res.statusCode() != 200) throw RbisException.of("HttpError", URI.create(url).getHost() + " answered " + res.statusCode());
                if (res.body().length() > 256 * 1024) throw RbisException.of("HttpError", "The weather list was too large.");
                return res.body();
            } catch (IOException e) {
                throw RbisException.of("HttpError", "Couldn't reach the weather service: " + e.getMessage()).error
                        .hint("Check the internet connection.").raise();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Weather request interrupted.");
            }
        });
    }

    /** The places in weather.json, cleaned the same way the board cleans them. */
    static List<Object> places(String json) {
        Object root = Json.parse(json);
        if (!(root instanceof RTable t) || !(t.get("cities") instanceof List<?> cities)) {
            throw RbisException.of("JsonError", "The weather data wasn't in the expected shape.");
        }
        List<Object> out = new ArrayList<>();
        for (Object o : cities.subList(0, Math.min(48, cities.size()))) {
            if (!(o instanceof RTable c)) continue;
            RTable p = new RTable();
            p.put("name", clean(c.get("name"), 40).isEmpty() ? "Unknown" : clean(c.get("name"), 40));
            p.put("country", clean(c.get("country"), 3));
            p.put("temp_c", num(c.get("temp_c")));
            p.put("feels_c", num(c.get("feels_c")));
            p.put("humidity", num(c.get("humidity")));
            p.put("wind_kph", num(c.get("wind_kph")));
            p.put("desc", clean(c.get("desc"), 40));
            String icon = c.get("icon") instanceof String s && List.of("clear", "cloud", "rain", "snow", "storm", "fog").contains(s) ? s : "cloud";
            p.put("icon", icon);
            p.put("is_day", !Boolean.FALSE.equals(c.get("is_day")));
            p.put("high_c", num(c.get("high_c")));
            p.put("low_c", num(c.get("low_c")));
            p.put("utc_offset_min", c.get("utc_offset_min") instanceof Long l && Math.abs(l) <= 900 ? l : null);
            List<Object> days = new ArrayList<>();
            if (c.get("forecast") instanceof List<?> f) {
                for (Object d : f.subList(0, Math.min(3, f.size()))) {
                    if (!(d instanceof RTable dm)) continue;
                    RTable day = new RTable();
                    day.put("day", clean(dm.get("day"), 3));
                    day.put("desc", clean(dm.get("desc"), 40));
                    day.put("high_c", num(dm.get("high_c")));
                    day.put("low_c", num(dm.get("low_c")));
                    days.add(day);
                }
            }
            p.put("forecast", days);
            out.add(p);
        }
        if (out.isEmpty()) throw RbisException.of("JsonError", "The weather list had no places.");
        return out;
    }

    private static String clean(Object v, int max) {
        if (!(v instanceof String s)) return "";
        String t = s.replaceAll("[\\u0000-\\u001f\\u007f-\\u009f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069]", "").strip();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static Object num(Object v) {
        if (v instanceof Long l && Math.abs(l) < 10000) return l.doubleValue();
        if (v instanceof Double d && Double.isFinite(d) && Math.abs(d) < 10000) return d;
        return null;
    }

    private static int nearest(List<Object> places) {
        int mine = java.time.ZonedDateTime.now().getOffset().getTotalSeconds() / 60;
        int best = 0, bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < places.size(); i++) {
            if (!(((RTable) places.get(i)).get("utc_offset_min") instanceof Long o)) continue;
            int diff = (int) Math.abs(o - mine) % 1440;
            if (diff > 720) diff = 1440 - diff;
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    static Object find(List<Object> places, String query) {
        String q = query.strip().toLowerCase(Locale.ROOT);
        for (Object o : places) {
            RTable p = (RTable) o;
            if (Values.str(p.get("name")).toLowerCase(Locale.ROOT).equals(q)) return p;
        }
        for (String how : List.of("starts", "contains")) {
            List<Object> hits = new ArrayList<>();
            for (Object o : places) {
                String n = Values.str(((RTable) o).get("name")).toLowerCase(Locale.ROOT);
                if (how.equals("starts") ? n.startsWith(q) : n.contains(q)) hits.add(o);
            }
            if (hits.size() == 1) return hits.get(0);
            if (hits.size() > 1) {
                List<String> names = new ArrayList<>();
                for (Object h : hits) names.add(Values.str(((RTable) h).get("name")));
                throw RbisException.value("\"" + query + "\" could be " + String.join(", ", names) + ". Be more exact.");
            }
        }
        throw RbisException.value("No place called \"" + query + "\".").error.hint("See them all with weather.places()").raise();
    }

    private static String card(Interpreter in, RTable p, boolean f) {
        String icon = Values.str(p.get("icon"));
        boolean day = Values.truthy(p.get("is_day"));
        String colour = icon.equals("clear") && !day ? "#8c6bc7" : switch (icon) {
            case "clear" -> "#f0a359";
            case "rain" -> "#6694d9";
            case "snow" -> "#e0e6f5";
            case "storm" -> "#c45478";
            case "fog" -> "#b3aba8";
            default -> "#9e8c99";
        };
        String glyph = switch (icon) {
            case "clear" -> day ? "☀" : "☾";
            case "rain" -> "☂";
            case "snow" -> "❄";
            case "storm" -> "⚡";
            case "fog" -> "≋";
            default -> "☁";
        };
        StringBuilder sb = new StringBuilder();
        String place = Values.str(p.get("name")) + (Values.str(p.get("country")).isEmpty() ? "" : ", " + p.get("country"));
        sb.append(in.colour(colour, glyph + "  ")).append(in.colour("#fff4f6", place)).append('\n');
        sb.append("   ").append(in.colour(colour, temp(p.get("temp_c"), f))).append("  ").append(p.get("desc"));
        sb.append(in.colour("#9e8c99", "   feels " + temp(p.get("feels_c"), f) + " · wind "
                + (p.get("wind_kph") == null ? "--" : f ? Math.round((Double) p.get("wind_kph") * 0.621371) + " mph" : Math.round((Double) p.get("wind_kph")) + " km/h")
                + " · humidity " + (p.get("humidity") == null ? "--" : Math.round((Double) p.get("humidity")) + "%")));
        if (p.get("forecast") instanceof List<?> days && !days.isEmpty()) {
            sb.append('\n');
            for (Object d : days) {
                RTable dm = (RTable) d;
                sb.append("   ").append(in.colour("#e7a3ad", Values.str(dm.get("day")))).append(' ')
                        .append(temp(dm.get("high_c"), f)).append(in.colour("#9e8c99", "/" + temp(dm.get("low_c"), f))).append("  ");
            }
        }
        sb.append('\n').append(in.colour("#9e8c99", "   EDX Live Weather"));
        return sb.toString();
    }

    private static String temp(Object c, boolean f) {
        if (!(c instanceof Double d)) return "--";
        return Math.round(f ? d * 9 / 5 + 32 : d) + "°";
    }

    // ============================================================================================== baafetch

    private static final String[] SHEEP = {
            "   .-~~~-.-~~~-.     ",
            "  (  ~   ~   ~  )_   ",
            " (  ~   RB    ~ (o o)",
            "  (  ~   ~   ~  )\\_/ ",
            "   `-~~~-'-~~~-'     ",
            "     ||      ||      ",
    };

    static RModule baafetch(Interpreter in, RModule hw) {
        RModule m = new RModule("baafetch", "gromfetch, RBIndustries edition");
        m.fn("info", a -> info(in))
                .fn("show", a -> {
                    RTable i = info(in);
                    boolean blue = "blue".equals(Values.str(a.named("baa", "red")));
                    String wool = blue ? "#78c2c0" : "#ec7a98";
                    List<String> rows = new ArrayList<>();
                    rows.add(in.colour("#fff4f6", Values.str(i.get("user")) + "@" + Values.str(i.get("host"))));
                    rows.add(in.colour("#4a2735", "─".repeat(24)));
                    for (String k : List.of("os", "kernel", "uptime", "shell", "desktop", "cpu", "gpu", "memory", "rbis")) {
                        Object v = i.get(k);
                        if (v == null || Values.str(v).isEmpty()) continue;
                        rows.add(in.colour("#e7a3ad", pad(k.substring(0, 1).toUpperCase(Locale.ROOT) + k.substring(1), 8)) + Values.str(v));
                    }
                    StringBuilder sb = new StringBuilder();
                    for (int r = 0; r < Math.max(SHEEP.length, rows.size()); r++) {
                        String art = r < SHEEP.length ? SHEEP[r] : " ".repeat(SHEEP[0].length());
                        sb.append(in.colour(wool, art)).append("  ").append(r < rows.size() ? rows.get(r) : "").append('\n');
                    }
                    String text = sb.toString().stripTrailing();
                    in.out.println(text);
                    return i;
                });
        return m;
    }

    private static String pad(String s, int w) {
        return s.length() >= w ? s + " " : s + " ".repeat(w - s.length());
    }

    static RTable info(Interpreter in) {
        RTable t = new RTable();
        t.put("user", System.getProperty("user.name"));
        String host;
        try {
            host = java.net.InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            host = "localhost";
        }
        t.put("host", host);
        String os = System.getProperty("os.name") + " " + System.getProperty("os.version");
        try {
            for (String l : Disk.readAllLines(Path.of("/etc/os-release"))) {
                if (l.startsWith("PRETTY_NAME=")) os = l.substring(12).replace("\"", "");
            }
        } catch (IOException ignored) {
            // not Linux
        }
        t.put("os", os);
        t.put("kernel", Shell.WINDOWS ? System.getProperty("os.version") : System.getProperty("os.version"));
        long up = SysLib.uptimeSeconds();
        t.put("uptime", (up / 86400 > 0 ? up / 86400 + "d " : "") + (up / 3600 % 24) + "h " + (up / 60 % 60) + "m");
        String shell = System.getenv("SHELL");
        t.put("shell", shell == null ? (Shell.WINDOWS ? "PowerShell / cmd" : "") : Path.of(shell).getFileName().toString());
        String de = System.getenv("XDG_CURRENT_DESKTOP");
        t.put("desktop", de == null ? (Shell.WINDOWS ? "Windows" : "") : de);
        RTable cpu = SysLib.cpu(in);
        t.put("cpu", Values.str(cpu.get("model")) + " (" + cpu.get("threads") + " threads)");
        List<Object> gpus = SysLib.gpus(in);
        List<String> names = new ArrayList<>();
        for (Object g : gpus) names.add(Values.str(((RTable) g).get("name")));
        t.put("gpu", names.isEmpty() ? "" : String.join(", ", names));
        t.put("memory", Math.round(SysLib.totalMemory() / 1073741824.0 * 10) / 10.0 + " GB");
        t.put("rbis", "RBIScript " + Version.VERSION + " (Java " + System.getProperty("java.version") + ")");
        return t;
    }
}
