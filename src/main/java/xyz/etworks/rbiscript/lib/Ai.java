package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.TypeRef;
import xyz.etworks.rbiscript.runtime.*;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The {@code ai} module: ask a language model, let it call your {@code @tool} functions, and pull structured data
 * out of text. It is off until you turn it on: with {@code ai.use(:anthropic)} (or :openai, :ollama, :mock), or
 * with {@code RBIS_AI}, or by having an {@code ANTHROPIC_API_KEY} / {@code OPENAI_API_KEY} set. Nothing is sent
 * anywhere until a script calls it.
 *
 * <p>One conversation model inside (user turns, model turns with tool calls, tool results); each provider turns it
 * into its own request format.
 */
public final class Ai {

    static final String ANTHROPIC_VERSION = "2026-10-21";
    static final String ANTHROPIC_MODEL = "claude-haiku-5-5";
    static final int MAX_TOOL_ROUNDS = 10;

    private Ai() {
    }

    // ============================================================================================== settings

    /** Which service, which model, and how to reach it. */
    static final class Settings {
        String provider; // anthropic, openai, ollama, mock, or null (off)
        String model;
        String key;
        String url;
        long maxTokens = 1024;
        final Deque<Object> mockReplies = new ArrayDeque<>();
        final List<Object> sent = new ArrayList<>(); // every request, provider-neutral, for ai.requests()
    }

    /** One turn of a conversation. */
    record Turn(String role, String text, List<Call> calls, List<Result> results) {
        static Turn user(String text) {
            return new Turn("user", text, List.of(), List.of());
        }
    }

    record Call(String id, String name, RTable input) {
    }

    record Result(String id, String name, String content) {
    }

    /** What came back: its text, any tool calls, and why it stopped. */
    record Reply(String text, List<Call> calls, String stop) {
    }

    private static String env(Interpreter in, String name) {
        Object v = in.getenv(name);
        return v == null ? null : Values.str(v);
    }

    static Settings settings(Interpreter in) {
        Object s = in.extras.get("ai");
        if (s instanceof Settings st) return st;
        Settings st = new Settings();
        String chosen = env(in, "RBIS_AI");
        if (chosen != null && !chosen.isBlank()) st.provider = chosen.strip().toLowerCase(Locale.ROOT);
        else if (env(in, "ANTHROPIC_API_KEY") != null) st.provider = "anthropic";
        else if (env(in, "OPENAI_API_KEY") != null) st.provider = "openai";
        if ("off".equals(st.provider)) st.provider = null;
        st.model = env(in, "RBIS_AI_MODEL");
        st.url = env(in, "RBIS_AI_URL");
        in.extras.put("ai", st);
        return st;
    }

    // ============================================================================================== the module

    public static RModule module(Interpreter in) {
        RModule m = new RModule("ai", "ask a language model (off until you turn it on)");
        m.fn("use", a -> {
            Settings s = settings(in);
            Object p = a.get(0);
            String name = p instanceof Sym sym ? sym.name : Values.str(p);
            if (!List.of("anthropic", "claude", "openai", "ollama", "mock", "off").contains(name)) {
                throw RbisException.of("ValueError", "ai.use(:" + name + "): use :anthropic, :openai, :ollama, :mock or :off.");
            }
            s.provider = name.equals("off") ? null : name.equals("claude") ? "anthropic" : name;
            Object model = a.named("model", null), key = a.named("key", null), url = a.named("url", null);
            if (model != null) s.model = Values.str(model);
            if (key != null) s.key = Values.str(key);
            if (url != null) s.url = Values.str(url);
            if (a.named("max_tokens", null) instanceof Long l) s.maxTokens = l;
            return status(s);
        });
        m.fn("off", a -> {
            settings(in).provider = null;
            return null;
        });
        m.fn("status", a -> status(settings(in)));
        m.fn("mock", a -> { // ai.mock(["a reply", {tool: "lookup", input: {city: "Glasgow"}}, "done"])
            Settings s = settings(in);
            s.provider = "mock";
            s.mockReplies.clear();
            for (Object o : Methods.toList(in, a.get(0), "mock")) s.mockReplies.add(o);
            s.sent.clear();
            return null;
        });
        m.fn("requests", a -> new ArrayList<>(settings(in).sent));
        m.fn("ask", a -> {
            List<Turn> convo = new ArrayList<>();
            convo.add(Turn.user(Values.str(a.get(0))));
            return converse(in, convo, a.named("system", null), a.named("model", null), a.named("max_tokens", null), tools(in, a));
        });
        m.fn("chat", a -> chat(in, a.named("system", null), tools(in, a)));
        m.fn("extract", a -> extract(in, Values.str(a.get(0)), a.arg(1, "as", null), a.named("instructions", null)));
        return m;
    }

    private static RTable status(Settings s) {
        RTable t = new RTable();
        t.put("on", s.provider != null);
        t.put("provider", s.provider == null ? null : Sym.of(s.provider));
        t.put("model", s.model != null ? s.model : "anthropic".equals(s.provider) ? ANTHROPIC_MODEL : null);
        return t;
    }

    /** The @tool functions a call may use: tools: [f, g], or tools: :all for every @tool function in the script. */
    private static List<RFunction> tools(Interpreter in, CallArgs a) {
        Object t = a.named("tools", null);
        List<RFunction> out = new ArrayList<>();
        if (t == null) return out;
        if (t instanceof Sym s && s.name.equals("all")) return new ArrayList<>(in.toolFunctions);
        for (Object o : Methods.toList(in, t, "tools")) {
            if (!(o instanceof RFunction f)) throw RbisException.type("tools: are functions (mark them @tool), not " + Values.typeName(o) + ".");
            out.add(f);
        }
        return out;
    }

    private static RTable chat(Interpreter in, Object system, List<RFunction> tools) {
        List<Turn> convo = new ArrayList<>();
        RTable c = new RTable();
        c.put("say", new NativeFn("say", a -> {
            convo.add(Turn.user(Values.str(a.get(0))));
            return converse(in, convo, system, a.named("model", null), a.named("max_tokens", null), tools);
        }));
        c.put("history", new NativeFn("history", a -> {
            List<Object> out = new ArrayList<>();
            for (Turn t : convo) {
                if (t.text() == null || t.text().isEmpty()) continue;
                RTable row = new RTable();
                row.put("role", Sym.of(t.role()));
                row.put("text", t.text());
                out.add(row);
            }
            return out;
        }));
        c.put("clear", new NativeFn("clear", a -> {
            convo.clear();
            return null;
        }));
        return c;
    }

    /** Sends the conversation, runs any tools the model asks for, and returns its final text. */
    static String converse(Interpreter in, List<Turn> convo, Object system, Object model, Object maxTokens, List<RFunction> tools) {
        Settings s = settings(in);
        if (s.provider == null) {
            throw RbisException.of("AIError", "AI is off, so nothing was sent.").error.hint(
                    "Turn it on with ai.use(:anthropic) and ANTHROPIC_API_KEY, ai.use(:openai) and OPENAI_API_KEY, "
                            + "ai.use(:ollama, model: \"llama3.2\") for a model on this computer, or ai.mock([...]) in tests.").raise();
        }
        Map<String, RFunction> byName = new LinkedHashMap<>();
        for (RFunction f : tools) byName.put(f.name, f);
        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            Reply r = send(in, s, convo, system == null ? null : Values.str(system), model == null ? null : Values.str(model),
                    maxTokens instanceof Long l ? l : s.maxTokens, tools);
            convo.add(new Turn("assistant", r.text(), r.calls(), List.of()));
            if (r.calls().isEmpty()) return r.text();
            List<Result> results = new ArrayList<>();
            for (Call c : r.calls()) results.add(new Result(c.id(), c.name(), runTool(in, byName.get(c.name()), c)));
            convo.add(new Turn("user", null, List.of(), results));
        }
        throw RbisException.of("AIError", "The model kept asking for tools (" + MAX_TOOL_ROUNDS + " rounds), so rbis stopped it.");
    }

    /** Runs one tool call; what it gives back (or its error) goes to the model as text. */
    private static String runTool(Interpreter in, RFunction f, Call c) {
        if (f == null) return "Error: there is no tool called " + c.name() + ".";
        try {
            Map<String, Object> named = new LinkedHashMap<>();
            for (var e : c.input().map.entrySet()) named.put(Values.str(e.getKey()), e.getValue());
            Object v = in.callFunction(f, new CallArgs(in, new ArrayList<>(), named, null));
            if (v == null) return "done";
            if (v instanceof String str) return str;
            if (v instanceof RTable || v instanceof List<?> || v instanceof RObject) return Json.stringify(v, false);
            return Values.str(v);
        } catch (RbisException e) {
            return "Error: " + e.error.kind + ": " + e.error.message;
        }
    }

    // ============================================================================================== extract

    /** Asks for JSON in a shape (a struct or class, or an example table) and builds the value from it. */
    private static Object extract(Interpreter in, String text, Object shape, Object instructions) {
        if (shape == null) throw RbisException.type("ai.extract(text, as: Shape): say what to make, a struct like Person or a table like {name: \"\", age: 0}.");
        RTable schema = schemaOf(shape);
        String prompt = "Read the text below and reply with only a JSON object that matches this JSON Schema, and nothing "
                + "else (no code fence). Use null for anything the text doesn't say.\n\nSchema:\n" + Json.stringify(schema, true)
                + (instructions == null ? "" : "\n\n" + Values.str(instructions)) + "\n\nText:\n" + text;
        List<Turn> convo = new ArrayList<>();
        convo.add(Turn.user(prompt));
        String reply = converse(in, convo, "You turn text into JSON exactly as asked.", null, null, List.of()).strip();
        int open = reply.indexOf('{'), close = reply.lastIndexOf('}');
        if (open < 0 || close < open) throw RbisException.of("AIError", "The model didn't reply with JSON: " + shorten(reply));
        Object parsed;
        try {
            parsed = Json.parse(reply.substring(open, close + 1));
        } catch (RbisException e) {
            throw RbisException.of("AIError", "The model's JSON didn't parse (" + e.error.message + "): " + shorten(reply));
        }
        if (!(parsed instanceof RTable t)) throw RbisException.of("AIError", "The model didn't reply with a JSON object.");
        if (shape instanceof RClass cls) {
            Map<String, Object> named = new LinkedHashMap<>();
            for (Node.VarDecl f : cls.allFields()) if (f.name() != null) named.put(f.name(), t.get(f.name()));
            return cls.call(in, new CallArgs(in, new ArrayList<>(), named, null));
        }
        return t;
    }

    private static String shorten(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    /** A JSON Schema for a struct or class, or for an example table ({name: "", age: 0, tags: [""]}). */
    static RTable schemaOf(Object shape) {
        RTable props = new RTable();
        List<Object> required = new ArrayList<>();
        if (shape instanceof RClass cls) {
            for (Node.VarDecl f : cls.allFields()) {
                if (f.name() == null) continue;
                props.set(f.name(), typeSchema(f.type()));
                required.add(f.name());
            }
        } else if (shape instanceof RTable t) {
            for (var e : t.map.entrySet()) {
                props.set(Values.str(e.getKey()), exampleSchema(e.getValue()));
                required.add(Values.str(e.getKey()));
            }
        } else {
            throw RbisException.type("ai.extract's shape is a struct or class, or an example table, not " + Values.typeName(shape) + ".");
        }
        RTable s = new RTable();
        s.put("type", "object");
        s.put("properties", props);
        s.put("required", required);
        return s;
    }

    static RTable typeSchema(TypeRef t) {
        RTable s = new RTable();
        if (t instanceof TypeRef.Nullable n) return typeSchema(n.inner());
        if (t instanceof TypeRef.Ranged r) return typeSchema(r.base());
        if (t instanceof TypeRef.Union u) {
            List<Object> enums = new ArrayList<>();
            for (TypeRef o : u.options()) if (o instanceof TypeRef.Literal l) enums.add(l.value());
            if (enums.size() == u.options().size()) {
                s.put("enum", enums);
                return s;
            }
        }
        String name = t instanceof TypeRef.Named n ? n.name().toLowerCase(Locale.ROOT) : "string";
        switch (name) {
            case "int", "long" -> s.put("type", "integer");
            case "float", "double", "dec", "decimal", "number" -> s.put("type", "number");
            case "bool", "boolean" -> s.put("type", "boolean");
            case "list", "array" -> {
                s.put("type", "array");
                TypeRef of = ((TypeRef.Named) t).args().isEmpty() ? null : ((TypeRef.Named) t).args().getFirst();
                s.put("items", of == null ? stringSchema() : typeSchema(of));
            }
            case "map", "table" -> s.put("type", "object");
            default -> s.put("type", "string");
        }
        return s;
    }

    private static RTable stringSchema() {
        RTable s = new RTable();
        s.put("type", "string");
        return s;
    }

    private static RTable exampleSchema(Object v) {
        RTable s = new RTable();
        switch (v) {
            case Long l -> s.put("type", "integer");
            case Double d -> s.put("type", "number");
            case Boolean b -> s.put("type", "boolean");
            case List<?> l -> {
                s.put("type", "array");
                s.put("items", l.isEmpty() ? stringSchema() : exampleSchema(l.getFirst()));
            }
            case RTable t -> {
                return schemaOf(t);
            }
            default -> s.put("type", "string");
        }
        return s;
    }

    /** A tool's description for the model: its name, @tool("what it does"), and its parameters as a schema. */
    static RTable toolSpec(RFunction f, boolean openai) {
        RTable props = new RTable();
        List<Object> required = new ArrayList<>();
        for (Node.Param p : f.params) {
            RTable ps = p.type() == null ? stringSchema() : typeSchema(p.type());
            props.set(p.name(), ps);
            if (p.def() == null && !(p.type() instanceof TypeRef.Nullable)) required.add(p.name());
        }
        RTable schema = new RTable();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", required);
        String description = "";
        for (Node.Decorator d : f.decorators) {
            if (d.name().equals("tool") && !d.args().isEmpty() && d.args().getFirst().value() instanceof Node.Lit lit) {
                description = Values.str(lit.value());
            }
        }
        RTable spec = new RTable();
        spec.put("name", f.name);
        spec.put("description", description.isEmpty() ? "The " + f.name.replace('_', ' ') + " tool." : description);
        if (openai) {
            spec.put("parameters", schema);
            RTable wrap = new RTable();
            wrap.put("type", "function");
            wrap.put("function", spec);
            return wrap;
        }
        spec.put("input_schema", schema);
        return spec;
    }

    // ============================================================================================== sending

    private static Reply send(Interpreter in, Settings s, List<Turn> convo, String system, String model, long maxTokens,
                              List<RFunction> tools) {
        s.sent.add(record(convo, system, tools));
        return switch (s.provider) {
            case "mock" -> mock(s);
            case "anthropic" -> anthropic(in, s, convo, system, model, maxTokens, tools);
            case "openai", "ollama" -> openai(in, s, convo, system, model, maxTokens, tools);
            default -> throw RbisException.of("AIError", "There's no AI provider called " + s.provider + ".").error
                    .hint("Use :anthropic, :openai, :ollama or :mock.").raise();
        };
    }

    /** What was sent, as a table (for ai.requests() in tests). */
    private static RTable record(List<Turn> convo, String system, List<RFunction> tools) {
        RTable r = new RTable();
        if (system != null) r.put("system", system);
        List<Object> msgs = new ArrayList<>();
        for (Turn t : convo) {
            RTable m = new RTable();
            m.put("role", Sym.of(t.role()));
            if (t.text() != null) m.put("text", t.text());
            if (!t.calls().isEmpty()) m.put("calls", new ArrayList<Object>(t.calls().stream().map(Call::name).toList()));
            if (!t.results().isEmpty()) m.put("results", new ArrayList<Object>(t.results().stream().map(Result::content).toList()));
            msgs.add(m);
        }
        r.put("messages", msgs);
        r.put("tools", new ArrayList<Object>(tools.stream().map(f -> (Object) f.name).toList()));
        return r;
    }

    private static Reply mock(Settings s) {
        Object next = s.mockReplies.poll();
        if (next == null) return new Reply("(the mock has no more replies)", List.of(), "end_turn");
        if (next instanceof RTable t && t.has("tool")) {
            RTable input = t.get("input") instanceof RTable i ? i : new RTable();
            return new Reply(t.has("text") ? Values.str(t.get("text")) : "", List.of(new Call("mock_" + s.sent.size(), Values.str(t.get("tool")), input)), "tool_use");
        }
        return new Reply(Values.str(next), List.of(), "end_turn");
    }

    // --- Anthropic's Messages API

    private static Reply anthropic(Interpreter in, Settings s, List<Turn> convo, String system, String model, long maxTokens,
                                   List<RFunction> tools) {
        String key = s.key != null ? s.key : env(in, "ANTHROPIC_API_KEY");
        if (key == null || key.isBlank()) {
            throw RbisException.of("AIError", "No Anthropic API key.").error
                    .hint("Set ANTHROPIC_API_KEY (from console.anthropic.com), or pass ai.use(:anthropic, key: ...).").raise();
        }
        RTable body = new RTable();
        body.put("model", model != null ? model : s.model != null ? s.model : ANTHROPIC_MODEL);
        body.put("max_tokens", maxTokens);
        if (system != null) body.put("system", system);
        List<Object> messages = new ArrayList<>();
        for (Turn t : convo) {
            RTable m = new RTable();
            m.put("role", t.role());
            if (!t.results().isEmpty()) {
                List<Object> blocks = new ArrayList<>();
                for (Result r : t.results()) {
                    RTable b = new RTable();
                    b.put("type", "tool_result");
                    b.put("tool_use_id", r.id());
                    b.put("content", r.content());
                    blocks.add(b);
                }
                m.put("content", blocks);
            } else if (!t.calls().isEmpty()) {
                List<Object> blocks = new ArrayList<>();
                if (t.text() != null && !t.text().isEmpty()) {
                    RTable b = new RTable();
                    b.put("type", "text");
                    b.put("text", t.text());
                    blocks.add(b);
                }
                for (Call c : t.calls()) {
                    RTable b = new RTable();
                    b.put("type", "tool_use");
                    b.put("id", c.id());
                    b.put("name", c.name());
                    b.put("input", c.input());
                    blocks.add(b);
                }
                m.put("content", blocks);
            } else {
                m.put("content", t.text() == null ? "" : t.text());
            }
            messages.add(m);
        }
        body.put("messages", messages);
        if (!tools.isEmpty()) {
            List<Object> specs = new ArrayList<>();
            for (RFunction f : tools) specs.add(toolSpec(f, false));
            body.put("tools", specs);
        }
        String base = s.url != null ? s.url.replaceAll("/+$", "") : "https://api.anthropic.com";
        RTable res = post(base + "/v1/messages", body, Map.of("Authorization", "Bearer " + key, "anthropic-version", ANTHROPIC_VERSION));
        StringBuilder text = new StringBuilder();
        List<Call> calls = new ArrayList<>();
        if (res.get("content") instanceof List<?> blocks) {
            for (Object o : blocks) {
                if (!(o instanceof RTable b)) continue;
                String type = Values.str(b.get("type"));
                if (type.equals("text")) text.append(Values.str(b.get("text")));
                else if (type.equals("tool_use")) {
                    calls.add(new Call(Values.str(b.get("id")), Values.str(b.get("name")), b.get("input") instanceof RTable i ? i : new RTable()));
                }
            }
        }
        String stop = res.get("stop_reason") == null ? "" : Values.str(res.get("stop_reason"));
        if (stop.equals("refusal") && calls.isEmpty() && text.isEmpty()) text.append("(the model declined to answer)");
        return new Reply(text.toString(), calls, stop);
    }

    // --- OpenAI-compatible chat completions (OpenAI, Ollama, LM Studio and others)

    private static Reply openai(Interpreter in, Settings s, List<Turn> convo, String system, String model, long maxTokens,
                                List<RFunction> tools) {
        boolean local = s.provider.equals("ollama");
        String key = s.key != null ? s.key : local ? null : env(in, "OPENAI_API_KEY");
        if (!local && (key == null || key.isBlank()) && s.url == null) {
            throw RbisException.of("AIError", "No OpenAI API key.").error.hint("Set OPENAI_API_KEY, or pass ai.use(:openai, key: ...).").raise();
        }
        String m = model != null ? model : s.model;
        if (m == null) {
            throw RbisException.of("AIError", "Say which model to use.").error.hint(local
                    ? "For example ai.use(:ollama, model: \"llama3.2\") (one you've pulled with ollama pull), or set RBIS_AI_MODEL."
                    : "For example ai.use(:openai, model: \"...\"), or set RBIS_AI_MODEL.").raise();
        }
        RTable body = new RTable();
        body.put("model", m);
        body.put(local || s.url != null ? "max_tokens" : "max_completion_tokens", maxTokens);
        List<Object> messages = new ArrayList<>();
        if (system != null) messages.add(msg("system", system));
        for (Turn t : convo) {
            if (!t.results().isEmpty()) {
                for (Result r : t.results()) {
                    RTable mm = msg("tool", r.content());
                    mm.put("tool_call_id", r.id());
                    messages.add(mm);
                }
            } else if (!t.calls().isEmpty()) {
                RTable mm = msg("assistant", t.text() == null ? "" : t.text());
                List<Object> calls = new ArrayList<>();
                for (Call c : t.calls()) {
                    RTable fn = new RTable();
                    fn.put("name", c.name());
                    fn.put("arguments", Json.stringify(c.input(), false));
                    RTable call = new RTable();
                    call.put("id", c.id());
                    call.put("type", "function");
                    call.put("function", fn);
                    calls.add(call);
                }
                mm.put("tool_calls", calls);
                messages.add(mm);
            } else {
                messages.add(msg(t.role(), t.text() == null ? "" : t.text()));
            }
        }
        body.put("messages", messages);
        if (!tools.isEmpty()) {
            List<Object> specs = new ArrayList<>();
            for (RFunction f : tools) specs.add(toolSpec(f, true));
            body.put("tools", specs);
        }
        String base = s.url != null ? s.url.replaceAll("/+$", "") : local ? "http://localhost:11434/v1" : "https://api.openai.com/v1";
        Map<String, String> headers = key == null ? Map.of() : Map.of("Authorization", "Bearer " + key);
        RTable res = post(base + "/chat/completions", body, headers);
        if (!(res.get("choices") instanceof List<?> choices) || choices.isEmpty() || !(choices.getFirst() instanceof RTable choice)) {
            throw RbisException.of("AIError", "The reply had no choices in it.");
        }
        RTable message = choice.get("message") instanceof RTable mm ? mm : new RTable();
        List<Call> calls = new ArrayList<>();
        if (message.get("tool_calls") instanceof List<?> tcs) {
            for (Object o : tcs) {
                if (!(o instanceof RTable tc) || !(tc.get("function") instanceof RTable fn)) continue;
                Object args = fn.get("arguments");
                RTable input;
                try {
                    input = args instanceof RTable at ? at : args == null ? new RTable() : (RTable) Json.parse(Values.str(args));
                } catch (RuntimeException e) {
                    input = new RTable();
                }
                calls.add(new Call(Values.str(tc.get("id")), Values.str(fn.get("name")), input));
            }
        }
        String text = message.get("content") == null ? "" : Values.str(message.get("content"));
        return new Reply(text, calls, choice.get("finish_reason") == null ? "" : Values.str(choice.get("finish_reason")));
    }

    private static RTable msg(String role, String content) {
        RTable m = new RTable();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    // ============================================================================================== HTTP

    private static HttpClient client;

    private static synchronized HttpClient client() {
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
        }
        return client;
    }

    private static RTable post(String url, RTable body, Map<String, String> headers) {
        Caps.net(URI.create(url));
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(180))
                .header("Content-Type", "application/json")
                .header("User-Agent", "rbis/" + xyz.etworks.rbiscript.Version.VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body, false), StandardCharsets.UTF_8));
        headers.forEach(b::header);
        HttpResponse<String> res = Gil.blocking(() -> {
            try {
                return client().send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw RbisException.of("AIError", "Couldn't reach " + URI.create(url).getHost() + ": " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("AIError", "Stopped while waiting for the model.");
            }
        });
        Object parsed;
        try {
            parsed = Json.parse(res.body());
        } catch (RuntimeException e) {
            parsed = null;
        }
        if (res.statusCode() / 100 != 2) {
            String detail = parsed instanceof RTable t && t.get("error") instanceof RTable err && err.get("message") != null
                    ? Values.str(err.get("message")) : res.body().length() > 300 ? res.body().substring(0, 300) : res.body();
            String why = switch (res.statusCode()) {
                case 401, 403 -> "The API key was turned down";
                case 404 -> "The model or address wasn't found";
                case 429 -> "Too many requests (rate limit); wait a little";
                case 529, 503 -> "The service is busy; try again soon";
                default -> "The request failed";
            };
            throw RbisException.of("AIError", why + " (" + res.statusCode() + "): " + detail);
        }
        if (!(parsed instanceof RTable t)) throw RbisException.of("AIError", "The reply wasn't JSON.");
        return t;
    }
}
