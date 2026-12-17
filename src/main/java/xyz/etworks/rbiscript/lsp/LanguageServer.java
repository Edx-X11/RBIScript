package xyz.etworks.rbiscript.lsp;

import xyz.etworks.rbiscript.Version;
import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.runtime.Binding;
import xyz.etworks.rbiscript.runtime.Interpreter;
import xyz.etworks.rbiscript.runtime.Json;
import xyz.etworks.rbiscript.runtime.RModule;
import xyz.etworks.rbiscript.runtime.RTable;
import xyz.etworks.rbiscript.runtime.RbisException;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code rbis lsp}: a Language Server Protocol server over stdin/stdout, so editors get RBIScript's own errors as
 * you type, completion, hover, go-to-definition and an outline. It uses the real parser, so what the editor says
 * is exactly what {@code rbis} would say. No libraries: JSON-RPC framing by hand, JSON through rbis's own reader.
 */
public final class LanguageServer {

    private final InputStream in;
    private final OutputStream out;
    private final Map<String, String> docs = new ConcurrentHashMap<>();
    private final Index index = new Index();
    private boolean shutdown;

    public LanguageServer(InputStream in, OutputStream out) {
        this.in = new BufferedInputStream(in);
        this.out = out;
    }

    /** Runs until the editor says exit (or closes the pipe). Returns the process exit code. */
    public int run() {
        try {
            while (true) {
                String body = read();
                if (body == null) return shutdown ? 0 : 1;
                Object msg;
                try {
                    msg = Json.parse(body);
                } catch (RuntimeException e) {
                    continue; // not JSON: ignore it
                }
                if (!(msg instanceof RTable m)) continue;
                String method = m.get("method") instanceof String s ? s : null;
                Object id = m.get("id");
                if (method == null) continue; // a reply to something we never ask
                if (method.equals("exit")) return shutdown ? 0 : 1;
                try {
                    Object result = handle(method, m.get("params") instanceof RTable p ? p : new RTable());
                    if (id != null) reply(id, result);
                } catch (RuntimeException e) {
                    if (id != null) error(id, -32603, String.valueOf(e.getMessage()));
                }
            }
        } catch (IOException e) {
            return 1;
        }
    }

    // ============================================================================================== methods

    private Object handle(String method, RTable p) throws IOException {
        switch (method) {
            case "initialize" -> {
                return initialize();
            }
            case "shutdown" -> {
                shutdown = true;
                return null;
            }
            case "textDocument/didOpen" -> {
                RTable doc = (RTable) p.get("textDocument");
                open((String) doc.get("uri"), (String) doc.get("text"));
                return null;
            }
            case "textDocument/didChange" -> {
                String uri = (String) ((RTable) p.get("textDocument")).get("uri");
                List<?> changes = list(p.get("contentChanges"));
                if (!changes.isEmpty() && changes.get(changes.size() - 1) instanceof RTable c) open(uri, (String) c.get("text"));
                return null;
            }
            case "textDocument/didClose" -> {
                String uri = (String) ((RTable) p.get("textDocument")).get("uri");
                docs.remove(uri);
                publish(uri, List.of());
                return null;
            }
            case "textDocument/completion" -> {
                return completion(p);
            }
            case "textDocument/hover" -> {
                return hover(p);
            }
            case "textDocument/definition" -> {
                return definition(p);
            }
            case "textDocument/documentSymbol" -> {
                return symbols(p);
            }
            case "textDocument/formatting" -> {
                return formatting(p);
            }
            default -> {
                return null; // notifications we don't need, and requests we don't support
            }
        }
    }

    private RTable initialize() {
        RTable caps = new RTable();
        caps.put("textDocumentSync", 1L); // the whole text on every change
        RTable completion = new RTable();
        completion.put("triggerCharacters", new ArrayList<Object>(List.of(".", ":")));
        caps.put("completionProvider", completion);
        caps.put("hoverProvider", true);
        caps.put("definitionProvider", true);
        caps.put("documentSymbolProvider", true);
        caps.put("documentFormattingProvider", true);
        RTable info = new RTable();
        info.put("name", "rbis");
        info.put("version", Version.VERSION);
        RTable r = new RTable();
        r.put("capabilities", caps);
        r.put("serverInfo", info);
        return r;
    }

    // ============================================================================================== diagnostics

    private void open(String uri, String text) throws IOException {
        docs.put(uri, text == null ? "" : text);
        publish(uri, diagnose(uri, docs.get(uri)));
    }

    /** RBIScript's own syntax errors for a document, as LSP diagnostics. */
    List<Object> diagnose(String uri, String text) {
        List<Object> out = new ArrayList<>();
        try {
            Parser.parse(new Source(name(uri), null, text));
        } catch (SyntaxError e) {
            String msg = e.getMessage() + (e.hint == null ? "" : "\n" + e.hint);
            out.add(diagnostic(text, e.line, e.col, msg, 1));
        } catch (RbisException e) {
            out.add(diagnostic(text, e.error.line > 0 ? e.error.line : 1, 1, e.error.message, 1));
        } catch (RuntimeException | StackOverflowError e) {
            // a parser problem shouldn't take the editor's server down
        }
        return out;
    }

    private RTable diagnostic(String text, int line, int col, String message, long severity) {
        String[] lines = text.split("\n", -1);
        int l = Math.max(0, Math.min(line - 1, lines.length - 1));
        String lineText = lines.length == 0 ? "" : lines[l];
        int c = Math.max(0, Math.min(col - 1, lineText.length()));
        int end = c;
        while (end < lineText.length() && Character.isLetterOrDigit(lineText.charAt(end)) || end < lineText.length() && lineText.charAt(end) == '_') end++;
        if (end == c) end = Math.min(lineText.length(), c + 1);
        RTable d = new RTable();
        d.put("range", range(l, c, l, end));
        d.put("severity", severity);
        d.put("source", "rbis");
        d.put("message", message);
        return d;
    }

    private void publish(String uri, List<Object> diagnostics) throws IOException {
        RTable params = new RTable();
        params.put("uri", uri);
        params.put("diagnostics", new ArrayList<>(diagnostics));
        notify("textDocument/publishDiagnostics", params);
    }

    // ============================================================================================== completion

    Object completion(RTable p) {
        String text = docs.getOrDefault(uri(p), "");
        int[] at = position(p);
        String line = lineText(text, at[0]);
        String before = line.substring(0, Math.min(at[1], line.length()));
        List<Object> items = new ArrayList<>();

        Matcher dotted = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)\\.([A-Za-z_0-9]*)$").matcher(before);
        if (dotted.find()) {
            String target = dotted.group(1);
            RModule module = index.module(target);
            if (module != null) {
                for (var e : module.members.entrySet()) {
                    boolean sub = e.getValue() instanceof RModule;
                    items.add(item(e.getKey(), sub ? 9 : 3, sub ? "module " + ((RModule) e.getValue()).name : target + "." + e.getKey() + "()", null));
                }
                return items;
            }
            Decls d = Decls.of(text);
            for (Decl decl : d.all) {
                if (decl.name.equals(target) && !decl.members.isEmpty()) {
                    for (String m : decl.members) items.add(item(m, 20, decl.kind + " " + decl.name, null));
                    return items;
                }
            }
            // unknown type: the methods every value kind has, so typing narrows them
            for (var e : Index.METHODS.entrySet()) {
                for (String m : e.getValue()) items.add(item(m, 2, e.getKey() + " method", null));
            }
            return dedupe(items);
        }
        if (before.matches(".*(^|[^\\w:]):[a-z_]*$")) { // :symbols: the system events
            for (String ev : xyz.etworks.rbiscript.runtime.Events.SYSTEM) items.add(item(ev, 21, "system event", null));
            return items;
        }
        for (String k : Index.KEYWORDS.keySet()) items.add(item(k, 14, "keyword", Index.KEYWORDS.get(k)));
        for (var e : index.globals().entrySet()) {
            boolean mod = e.getValue() instanceof RModule;
            items.add(item(e.getKey(), mod ? 9 : 3, mod ? "module: " + ((RModule) e.getValue()).about : "built-in", null));
        }
        for (Decl d : Decls.of(text).all) {
            if (!d.kind.equals("rule")) items.add(item(d.name, d.completionKind(), d.signature, d.doc)); // a rule's name is a string
        }
        return dedupe(items);
    }

    private static List<Object> dedupe(List<Object> items) {
        Map<String, Object> seen = new LinkedHashMap<>();
        for (Object o : items) seen.putIfAbsent((String) ((RTable) o).get("label"), o);
        return new ArrayList<>(seen.values());
    }

    private static RTable item(String label, long kind, String detail, String doc) {
        RTable t = new RTable();
        t.put("label", label);
        t.put("kind", kind);
        if (detail != null) t.put("detail", detail);
        if (doc != null && !doc.isBlank()) t.put("documentation", markdown(doc));
        return t;
    }

    // ============================================================================================== hover

    Object hover(RTable p) {
        String text = docs.getOrDefault(uri(p), "");
        int[] at = position(p);
        String line = lineText(text, at[0]);
        String word = wordAt(line, at[1]);
        if (word == null) return null;
        String qualified = qualifiedAt(line, at[1]);
        StringBuilder md = new StringBuilder();
        // module.member
        if (qualified.contains(".")) {
            String owner = qualified.substring(0, qualified.lastIndexOf('.'));
            RModule m = index.module(owner);
            if (m != null && m.members.containsKey(word)) {
                Object v = m.members.get(word);
                if (v instanceof RModule sub) md.append("```rbis\nmodule ").append(owner).append('.').append(word).append("\n```\n").append(sub.about);
                else md.append("```rbis\n").append(owner).append('.').append(word).append("(...)\n```\nIn the `").append(m.name).append("` module: ").append(m.about).append('.');
                return hoverResult(md.toString());
            }
        }
        RModule module = index.module(word);
        if (module != null && !qualified.contains(".")) {
            md.append("```rbis\nmodule ").append(word).append("\n```\n").append(module.about).append("\n\n")
                    .append(String.join(", ", module.members.keySet().stream().map(k -> "`" + k + "`").toList()));
            return hoverResult(md.toString());
        }
        Decl decl = Decls.of(text).nearest(word, at[0] + 1);
        if (decl != null) {
            md.append("```rbis\n").append(decl.signature).append("\n```");
            if (decl.doc != null && !decl.doc.isBlank()) md.append("\n").append(decl.doc);
            return hoverResult(md.toString());
        }
        if (Index.KEYWORDS.containsKey(word)) return hoverResult("**" + word + "**: " + Index.KEYWORDS.get(word));
        if (index.globals().containsKey(word)) return hoverResult("```rbis\n" + word + "(...)\n```\nA built-in function.");
        return null;
    }

    private static RTable hoverResult(String markdown) {
        RTable r = new RTable();
        r.put("contents", markdown(markdown));
        return r;
    }

    // ============================================================================================== definition and outline

    Object definition(RTable p) {
        String uri = uri(p);
        String text = docs.getOrDefault(uri, "");
        int[] at = position(p);
        String word = wordAt(lineText(text, at[0]), at[1]);
        if (word == null) return null;
        Decl d = Decls.of(text).nearest(word, at[0] + 1);
        if (d == null) return null;
        RTable loc = new RTable();
        loc.put("uri", uri);
        loc.put("range", range(d.line - 1, d.col - 1, d.line - 1, d.col - 1 + d.name.length()));
        return loc;
    }

    Object symbols(RTable p) {
        String text = docs.getOrDefault(uri(p), "");
        List<Object> out = new ArrayList<>();
        for (Decl d : Decls.of(text).top) out.add(symbol(d));
        return out;
    }

    private RTable symbol(Decl d) {
        RTable s = new RTable();
        s.put("name", d.name);
        s.put("detail", d.signature);
        s.put("kind", d.symbolKind());
        int endLine = Math.max(d.line, d.endLine);
        s.put("range", range(d.line - 1, 0, endLine - 1, 0));
        s.put("selectionRange", range(d.line - 1, d.col - 1, d.line - 1, d.col - 1 + d.name.length()));
        List<Object> kids = new ArrayList<>();
        for (Decl c : d.children) kids.add(symbol(c));
        if (!kids.isEmpty()) s.put("children", kids);
        return s;
    }

    // ============================================================================================== helpers

    private static String uri(RTable p) {
        return (String) ((RTable) p.get("textDocument")).get("uri");
    }

    private static int[] position(RTable p) {
        RTable pos = (RTable) p.get("position");
        return new int[]{((Long) pos.get("line")).intValue(), ((Long) pos.get("character")).intValue()};
    }

    private static String lineText(String text, int line) {
        String[] lines = text.split("\n", -1);
        return line >= 0 && line < lines.length ? lines[line].replace("\r", "") : "";
    }

    static String wordAt(String line, int ch) {
        int s = Math.min(ch, line.length()), e = s;
        while (s > 0 && isWord(line.charAt(s - 1))) s--;
        while (e < line.length() && isWord(line.charAt(e))) e++;
        return s == e ? null : line.substring(s, e);
    }

    /** The dotted name around a position: hovering "read" in fs.read gives "fs.read". */
    static String qualifiedAt(String line, int ch) {
        int s = Math.min(ch, line.length()), e = s;
        while (s > 0 && (isWord(line.charAt(s - 1)) || line.charAt(s - 1) == '.')) s--;
        while (e < line.length() && isWord(line.charAt(e))) e++;
        return line.substring(s, e);
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** Format Document in an editor: rbis fmt's layout, as one edit over the whole text (none if it's already tidy). */
    private Object formatting(RTable p) {
        String uri = uri(p);
        String text = docs.getOrDefault(uri, "");
        xyz.etworks.rbiscript.Formatter.Result r = xyz.etworks.rbiscript.Formatter.format(uri.substring(uri.lastIndexOf('/') + 1), text);
        List<Object> edits = new ArrayList<>();
        if (!r.ok() || r.text().equals(text)) return edits;
        int lines = text.split("\n", -1).length;
        RTable edit = new RTable();
        edit.put("range", range(0, 0, lines, 0));
        edit.put("newText", r.text());
        edits.add(edit);
        return edits;
    }

    private static RTable range(int l1, int c1, int l2, int c2) {
        RTable r = new RTable();
        r.put("start", pos(l1, c1));
        r.put("end", pos(l2, c2));
        return r;
    }

    private static RTable pos(int l, int c) {
        RTable t = new RTable();
        t.put("line", (long) Math.max(0, l));
        t.put("character", (long) Math.max(0, c));
        return t;
    }

    private static RTable markdown(String text) {
        RTable t = new RTable();
        t.put("kind", "markdown");
        t.put("value", text);
        return t;
    }

    private static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }

    private static String name(String uri) {
        try {
            return Path.of(URI.create(uri)).getFileName().toString();
        } catch (RuntimeException e) {
            return uri.substring(uri.lastIndexOf('/') + 1);
        }
    }

    // ============================================================================================== JSON-RPC framing

    private String read() throws IOException {
        int length = -1;
        StringBuilder header = new StringBuilder();
        while (true) {
            int b = in.read();
            if (b < 0) return null;
            if (b == '\n') {
                String h = header.toString().strip();
                header.setLength(0);
                if (h.isEmpty()) {
                    if (length >= 0) break;
                    continue;
                }
                int colon = h.indexOf(':');
                if (colon > 0 && h.substring(0, colon).strip().equalsIgnoreCase("Content-Length")) {
                    length = Integer.parseInt(h.substring(colon + 1).strip());
                }
            } else {
                header.append((char) b);
            }
        }
        byte[] body = in.readNBytes(length);
        if (body.length < length) return null;
        return new String(body, StandardCharsets.UTF_8);
    }

    private synchronized void send(RTable msg) throws IOException {
        msg.put("jsonrpc", "2.0");
        byte[] body = Json.stringify(msg, false).getBytes(StandardCharsets.UTF_8);
        out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private void reply(Object id, Object result) throws IOException {
        RTable r = new RTable();
        r.put("id", id);
        r.put("result", result); // a null result is written as null, as LSP wants
        send(r);
    }

    private void error(Object id, long code, String message) throws IOException {
        RTable e = new RTable();
        e.put("code", code);
        e.put("message", message);
        RTable r = new RTable();
        r.put("id", id);
        r.put("error", e);
        send(r);
    }

    private void notify(String method, RTable params) throws IOException {
        RTable r = new RTable();
        r.put("method", method);
        r.put("params", params);
        send(r);
    }

    // ============================================================================================== what rbis knows

    /** Built-ins and modules, read from a real (silent) interpreter so the list is never out of date. */
    /** The hover text for a keyword (for rbis explain and the prompt's :doc), or null. */
    public static String keywordDoc(String word) {
        return Index.KEYWORDS.get(word);
    }

    static final class Index {
        private Map<String, Object> globals;

        static final Map<String, String> KEYWORDS = new TreeMap<>(Map.ofEntries(
                Map.entry("let", "A name that can't be changed: `let x = 1` or `let x: Int = 1`."),
                Map.entry("var", "A name that can change: `var count = 0`."),
                Map.entry("fn", "A function: `fn add(a: Int, b: Int): Int { a + b }`."),
                Map.entry("class", "A class with fields, `init`, methods, properties and states."),
                Map.entry("struct", "A value type with named fields, compared by value."),
                Map.entry("enum", "Variants, optionally with data: `enum Net { Up(ip: String), Down }`."),
                Map.entry("interface", "Methods (or fields) a type must have."),
                Map.entry("match", "Pattern matching: `match x { 1..9 => ..., _ => ... }`."),
                Map.entry("spawn", "Runs code in the background and gives a task to `await`."),
                Map.entry("await", "Waits for a task (or a list of tasks) and gives its result."),
                Map.entry("after", "Runs code later without waiting: `after 5.sec => ...`."),
                Map.entry("supervisor", "Restarts failed tasks: strategy `:one_for_one`, `:one_for_all` or `:rest_for_one`."),
                Map.entry("script", "A Papyrus-style script with `on init`, timers and `on event(:name)`."),
                Map.entry("service", "Code that runs in the background: `service Name(start: :login) { }`. `rbis service install file.rbis` makes it a systemd unit, Windows scheduled task or LaunchAgent."),
                Map.entry("grain", "One object per id that takes one call at a time: `grain Wallet { }`, then `Wallet.get(\"maddie\")`. With `@persist` its fields are kept between runs."),
                Map.entry("dialect", "A little language for `#[ ]` blocks (from Rebol): `dialect Lights { on (room: Word) => ... }`, then `Lights #[on kitchen]`. Phrases are words and `(slot: Type)`s; `?` makes a part optional, `...` takes several."),
                Map.entry("asm!", "x86-64 assembly inside `unsafe`: `asm!(\"mov rax, rdi; add rax, rsi\", 2, 3)`. Arguments in rdi, rsi, rdx, rcx, r8, r9; the answer in rax."),
                Map.entry("kernel_hook", "`@kernel_hook(\"tracepoint:syscalls:sys_enter_openat\", fields: {file: \"str(args.filename)\"})` on a fn: runs when it happens in the Linux kernel (eBPF, through bpftrace)."),
                Map.entry("assert", "Checks something is true: `assert total == 3` or `assert ok, \"why\"`. On failure it shows the code and both sides of a comparison."),
                Map.entry("extern", "A C function: `extern \"c\" fn strlen(s: string): u64`, called inside `unsafe { }`. Types: i8-i64, u8-u64, f32, f64, bool, string, pointers."),
                Map.entry("layout", "C-style memory layout: `layout Header packed { magic: u32, flags: u8 { ready: 1, mode: 3 }, name: char[16] }`. `Header.new()`, `Header.at(ptr)`, `.size`, `.offset_of(name)`."),
                Map.entry("unsafe", "Raw memory and C calls happen inside `unsafe { }`: `*p`, `p[i]`, `extern` functions, `mem.view`, `mem.string`."),
                Map.entry("platform", "The only way an `app` reaches the world (from Roc): `platform Notes(read: [p\"~/notes\"]) { fn today() => ... }`. Its settings limit the platform itself; its functions (not `_names`) are all an app gets."),
                Map.entry("app", "Runs with no access of its own and none of the script's names: `app \"todo\" uses Notes, Console { say(today()) }`."),
                Map.entry("with", "Runs a block with limits: `with caps(read: [p\"~/notes\"], run: [\"git\"]) { ... }`. The block, and the tasks, timers and functions it makes, can touch only what's listed."),
                Map.entry("select", "A query: `select p.name from p in people where p.age >= 18 order by p.age desc limit 3`. Also `group by key into g`, `having`, `offset` and `select distinct`."),
                Map.entry("rule", "Runs when its condition turns true: `rule \"low health\" when player.hp < 20 { ... }`. The `rules` module lists them and switches them off and on."),
                Map.entry("pre", "The value a variable had before its latest change: `pre(x)`, or `pre(x, 0)` when it hasn't changed yet."),
                Map.entry("fuzz", "A test RBIScript fills in: `fuzz \"name\" (text: String) { }` runs with many made-up values and shrinks any failure."),
                Map.entry("peg", "A Janet-style grammar: `peg { n: capture(digits), \"bpm\" }`."),
                Map.entry("expect", "Answers an interactive command's prompts: `expect $ cmd { on \"?\" => send \"y\\n\" }`."),
                Map.entry("import", "Uses a module or file: `import rbi.rose`, `import \"helpers.rbis\"`."),
                Map.entry("try", "Catches errors: `try { ... } catch (IOError e) { ... }`."),
                Map.entry("defer", "Runs at the end of the function, however it ends."),
                Map.entry("using", "Closes a resource at the end of the block."),
                Map.entry("for", "Loops: `for x in list`, `for i, x in list`, `for k, v in table`."),
                Map.entry("while", "Loops while a condition holds."),
                Map.entry("loop", "Loops until `break`."),
                Map.entry("return", "Gives back a value from a function."),
                Map.entry("if", "`if cond { } else if other { } else { }`, or after a statement: `retry() if failed`."),
                Map.entry("unless", "The opposite of if: `retry() unless connected`."),
                Map.entry("coroutine", "Lua-style: `coroutine { yield(1) }`, then `.resume()`."),
                Map.entry("test", "A test block: `test \"adds\" { assert(1 + 1 == 2) }`, run by `rbis test`."),
                Map.entry("behavior", "An event-driven object with `@synced` fields and events by name."),
                Map.entry("view", "A text-drawn view with `@state` fields and a `body`."),
                Map.entry("null", "No value."), Map.entry("true", "Yes."), Map.entry("false", "No."),
                Map.entry("self", "The object a method belongs to."), Map.entry("super", "The parent class.")));

        /** Methods by kind of value (for completion after a dot when the type isn't known). */
        static final Map<String, List<String>> METHODS = new LinkedHashMap<>();

        static {
            METHODS.put("List", List.of("map", "select", "filter", "where", "reject", "reduce", "each", "each_with_index", "sort",
                    "sorted", "sort_by", "order_by", "order_by_desc", "reverse", "reversed", "join", "sum", "min", "max", "avg",
                    "any", "all", "none", "first", "last", "find", "find_index", "take", "skip", "take_while", "distinct",
                    "group_by", "partition", "chunk", "flatten", "zip", "slice", "push", "pop", "insert", "remove", "contains",
                    "index_of", "count", "len", "copy", "shuffled", "random"));
            METHODS.put("String", List.of("upper", "lower", "trim", "split", "lines", "starts_with", "ends_with", "contains",
                    "replace", "pad_left", "pad_right", "center", "capitalize", "title", "substring", "slice", "matches",
                    "find_all", "regex_replace", "format", "count", "bytes", "sha256", "repeat", "len", "json"));
            METHODS.put("Table", List.of("keys", "values", "items", "get", "has", "set", "remove", "merge", "each",
                    "map_values", "filter", "to_json"));
        }

        Map<String, Object> globals() {
            if (globals == null) {
                Map<String, Object> g = new TreeMap<>();
                try {
                    PrintStream quiet = new PrintStream(OutputStream.nullOutputStream());
                    Interpreter in = new Interpreter(quiet, quiet, false);
                    for (var e : in.globals.vars.entrySet()) {
                        if (!e.getKey().startsWith("__")) g.put(e.getKey(), ((Binding) e.getValue()).value);
                    }
                } catch (RuntimeException e) {
                    // no built-ins then; keywords and the file's own names still work
                }
                globals = g;
            }
            return globals;
        }

        /** The module a dotted name refers to (fs, sys.pkg, rbi.rose...), or null. */
        RModule module(String dotted) {
            String[] parts = dotted.split("\\.");
            Object cur = globals().get(parts[0]);
            for (int i = 1; i < parts.length && cur != null; i++) {
                cur = cur instanceof RModule m ? m.members.get(parts[i]) : null;
            }
            return cur instanceof RModule m ? m : null;
        }
    }

    /** A declaration in the document: where it is, how it reads, and what's inside it. */
    static final class Decl {
        final String kind, name, signature;
        String doc;
        final int line, col;
        int endLine;
        final List<String> members = new ArrayList<>();
        final List<Decl> children = new ArrayList<>();

        Decl(String kind, String name, String signature, int line, int col) {
            this.kind = kind;
            this.name = name;
            this.signature = signature;
            this.line = line;
            this.col = col;
        }

        long completionKind() {
            return switch (kind) {
                case "fn" -> 3;
                case "method" -> 2;
                case "class", "behavior", "view", "script", "grain", "dialect" -> 7;
                case "struct" -> 22;
                case "enum" -> 13;
                case "interface" -> 8;
                case "field" -> 5;
                case "param" -> 6;
                default -> 6;
            };
        }

        long symbolKind() {
            return switch (kind) {
                case "fn" -> 12;
                case "method" -> 6;
                case "class", "behavior", "view", "script", "supervisor", "service", "grain", "dialect" -> 5;
                case "platform" -> 2;
                case "layout" -> 23;
                case "struct" -> 23;
                case "enum" -> 10;
                case "interface" -> 11;
                case "field" -> 8;
                case "variant" -> 22;
                case "type" -> 26;
                case "let" -> 14;
                case "rule" -> 24;
                default -> 13;
            };
        }
    }

    /** Every declaration in a document, found by walking the syntax tree (the last good parse if it has errors). */
    static final class Decls {
        final List<Decl> all = new ArrayList<>();
        final List<Decl> top = new ArrayList<>();
        private final String[] lines;

        private static final Map<String, Decls> CACHE = new ConcurrentHashMap<>();

        private Decls(String text) {
            this.lines = text.split("\n", -1);
        }

        static Decls of(String text) {
            Decls cached = CACHE.get(text);
            if (cached != null) return cached;
            Decls d = new Decls(text);
            Node.Block program;
            try {
                program = Parser.parse(new Source("<editor>", null, text));
            } catch (RuntimeException | StackOverflowError e) {
                program = lastGood(text);
                if (program == null) return d;
            }
            for (Node n : program.stmts()) d.collect(n, null, 0);
            if (CACHE.size() > 32) CACHE.clear();
            CACHE.put(text, d);
            return d;
        }

        /** While a line is half-typed, parse without it so the rest of the file still has its names. */
        private static Node.Block lastGood(String text) {
            String[] ls = text.split("\n", -1);
            for (int cut = ls.length - 1; cut >= 0 && cut >= ls.length - 40; cut--) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ls.length; i++) sb.append(i == cut ? "" : ls[i]).append('\n');
                try {
                    return Parser.parse(new Source("<editor>", null, sb.toString()));
                } catch (RuntimeException | StackOverflowError ignored) {
                    // try without another line
                }
            }
            return null;
        }

        /** The declaration of {@code name} that's in force at {@code line}: the last one at or before it. */
        Decl nearest(String name, int line) {
            Decl best = null;
            for (Decl d : all) {
                if (!d.name.equals(name)) continue;
                if (d.line <= line && (best == null || d.line >= best.line)) best = d;
            }
            if (best != null) return best;
            for (Decl d : all) if (d.name.equals(name)) return d; // declared later (functions and types are hoisted)
            return null;
        }

        private void collect(Object o, Decl parent, int depth) {
            if (o == null || depth > 200) return;
            if (o instanceof List<?> l) {
                for (Object x : l) collect(x, parent, depth + 1);
                return;
            }
            if (!(o instanceof Record r)) return;
            Decl made = declare(r, parent);
            Decl owner = made != null && !made.kind.equals("let") && !made.kind.equals("var") ? made : parent;
            for (RecordComponent c : r.getClass().getRecordComponents()) {
                Object v;
                try {
                    v = c.getAccessor().invoke(r);
                } catch (ReflectiveOperationException e) {
                    continue;
                }
                if (v instanceof Record || v instanceof List<?>) collect(v, owner, depth + 1);
            }
        }

        private Decl declare(Record r, Decl parent) {
            Decl d = switch (r) {
                case Node.FnDecl f when f.name() != null && !isTestBlock(f) -> {
                    String sig = "fn " + f.name() + "(" + params(f.params()) + ")" + (f.ret() == null ? "" : ": " + f.ret());
                    Decl x = make(parent != null && isType(parent) ? "method" : "fn", f.name(), sig, f.pos());
                    for (Node.Param p : f.params()) {
                        Decl pd = make("param", p.name(), p.name() + (p.type() == null ? "" : ": " + p.type()) + "  (parameter of " + f.name() + ")", f.pos());
                        if (pd != null) all.add(pd);
                    }
                    yield x;
                }
                case Node.VarDecl v when v.name() != null -> make(parent != null && isType(parent) ? "field" : v.kind().equals("let") || v.kind().equals("const") ? "let" : "var",
                        v.name(), v.kind() + " " + v.name() + (v.type() == null ? "" : ": " + v.type()), v.pos());
                case Node.ClassDecl c -> {
                    Decl x = make(c.kind(), c.name(), c.kind() + " " + c.name()
                            + (c.supers().isEmpty() ? "" : " : " + String.join(", ", c.supers().stream().map(Object::toString).toList())), c.pos());
                    if (x != null) {
                        for (Node.VarDecl f : c.fields()) if (f.name() != null) x.members.add(f.name());
                        for (Node.FnDecl m : c.methods()) if (m.name() != null) x.members.add(m.name());
                    }
                    yield x;
                }
                case Node.EnumDecl e -> {
                    Decl x = make("enum", e.name(), "enum " + e.name() + " { " + String.join(", ",
                            e.variants().stream().map(Node.EnumVariant::name).toList()) + " }", e.pos());
                    if (x != null) {
                        for (Node.EnumVariant v : e.variants()) {
                            x.members.add(v.name());
                            Decl vd = make("variant", v.name(), e.name() + "." + v.name()
                                    + (v.fieldNames() == null || v.fieldNames().isEmpty() ? "" : "(" + String.join(", ", v.fieldNames()) + ")"), e.pos());
                            if (vd != null) {
                                x.children.add(vd);
                                all.add(vd);
                            }
                        }
                    }
                    yield x;
                }
                case Node.InterfaceDecl i -> make("interface", i.name(), "interface " + i.name(), i.pos());
                case Node.TypeAlias t -> make("type", t.name(), "type " + t.name() + " = " + t.type(), t.pos());
                case Node.Supervisor s -> make("supervisor", s.name(), "supervisor " + s.name(), s.pos());
                case Node.Service s -> make("service", s.name(), "service " + s.name(), s.pos());
                case Node.Dialect di -> make("dialect", di.name(), "dialect " + di.name(), di.pos());
                case Node.Platform pl -> make("platform", pl.name(), "platform " + pl.name(), pl.pos());
                case Node.Layout ly -> make("layout", ly.name(), "layout " + ly.name() + (ly.packed() ? " packed" : ""), ly.pos());
                case Node.Extern ex -> make("fn", ex.name(), "extern \"" + ex.lib() + "\" fn " + ex.name() + "(" + params(ex.params()) + ")"
                        + (ex.ret() == null ? "" : ": " + ex.ret()), ex.pos());
                case Node.Rule ru -> make("rule", ru.name(), "rule \"" + ru.name() + "\" when ...", ru.pos());
                default -> null;
            };
            if (d == null) return null;
            d.doc = docAbove(d.line);
            d.endLine = endOf(d.line);
            all.add(d);
            if (parent == null) top.add(d);
            else if (!d.kind.equals("param")) parent.children.add(d);
            return d;
        }

        private static boolean isTestBlock(Node.FnDecl f) {
            return f.decorators().stream().anyMatch(dec -> dec.name().equals("test") || dec.name().equals("bench"));
        }

        private static boolean isType(Decl d) {
            return List.of("class", "struct", "behavior", "view", "script", "grain", "interface", "enum").contains(d.kind);
        }

        /** A declaration's name sits after its keyword: find it on the line so the editor highlights the name. */
        private Decl make(String kind, String name, String sig, Node.Pos pos) {
            if (name == null || name.isEmpty()) return null;
            int line = pos.line();
            int col = pos.col();
            if (line >= 1 && line <= lines.length) {
                String text = lines[line - 1];
                Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(text);
                if (m.find(Math.max(0, Math.min(col - 1, text.length())))) col = m.start() + 1;
                else if (m.find(0)) col = m.start() + 1;
            }
            return new Decl(kind, name, sig, line, col);
        }

        /** The // comment lines just above a declaration (skipping @decorators). */
        private String docAbove(int line) {
            List<String> out = new ArrayList<>();
            for (int i = line - 2; i >= 0; i--) {
                String t = lines[i].strip();
                if (t.startsWith("@")) continue;
                if (!t.startsWith("//")) break;
                out.add(0, t.replaceFirst("^/+\\s?", ""));
            }
            return out.isEmpty() ? null : String.join("\n", out);
        }

        /** Where a declaration's { } block ends (for the outline), by counting braces outside strings. */
        private int endOf(int line) {
            if (line < 1 || line > lines.length) return line;
            boolean braceHere = lines[line - 1].contains("{");
            boolean braceNext = line < lines.length && lines[line].strip().startsWith("{");
            if (!braceHere && !braceNext) return line; // a field or one-line declaration
            int depth = 0;
            boolean opened = false;
            for (int i = line - 1; i < lines.length; i++) {
                String t = lines[i];
                boolean inStr = false;
                char q = 0;
                for (int k = 0; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if (inStr) {
                        if (c == '\\') k++;
                        else if (c == q) inStr = false;
                    } else if (c == '"' || c == '\'' || c == '`') {
                        inStr = true;
                        q = c;
                    } else if (c == '/' && k + 1 < t.length() && t.charAt(k + 1) == '/') {
                        break;
                    } else if (c == '{') {
                        depth++;
                        opened = true;
                    } else if (c == '}') {
                        depth--;
                    }
                }
                if (opened && depth <= 0) return i + 1;
                if (!opened && i > line + 1) return line;
            }
            return line;
        }

        private static String params(List<Node.Param> ps) {
            List<String> out = new ArrayList<>();
            for (Node.Param p : ps) {
                out.add((p.rest() ? "..." : "") + p.name() + (p.type() == null ? "" : ": " + p.type()) + (p.def() == null ? "" : " = …"));
            }
            return String.join(", ", out);
        }
    }

    /** For tests: feeds framed messages in and gives back what the server wrote. */
    static String roundTrip(String... messages) {
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        for (String m : messages) {
            byte[] b = m.getBytes(StandardCharsets.UTF_8);
            input.writeBytes(("Content-Length: " + b.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            input.writeBytes(b);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        new LanguageServer(new java.io.ByteArrayInputStream(input.toByteArray()), output).run();
        return output.toString(StandardCharsets.UTF_8);
    }
}
