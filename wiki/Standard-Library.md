# Standard library

Every module is ready to use without importing; `import name` (or `import sys.pkg`, `import x as y`) just makes it
clear what a script uses. Files and shell tools are on [[Shell and System]]; the RBIndustries modules are on
[[RBI Modules]].

## Built-in functions

| Function | What it does |
| --- | --- |
| `print(a, b, sep: " ", end: "\n")`, `eprint(...)` | Print to the output or to the error output |
| `input(prompt)` | Read a line (null at the end of input) |
| `len(x)`, `type_of(x)`, `str(x)`, `repr(x)` | Size, type name, text, code-like text |
| `int(x)`, `float(x)`, `dec(x)`, `bool(x)`, `sym(x)`, `path(x)`, `list(x)`, `tuple(...)`, `table(k: v)` | Conversions |
| `range(to)`, `range(from, to, step)` | Ranges like Python's (end left out) |
| `min max sum abs round sorted reversed zip enumerate` | The usual helpers |
| `format("%d of %d", a, b)` and `"%5.1f" % [x]` | printf-style formatting |
| `sleep(250.ms)` | Wait (other tasks keep running) |
| `hash(text)` | SHA-256 of text, as hex |
| `uuid()`, `now()` | A random id; the time now (ISO 8601) |
| `regex('\d+')` | A pattern with `.matches(text)`, `.find(text)` (first match or null), `.match(text)` (groups by number and name, `at`), `.find_all(text)`, `.replace(text, with)` and `.split(text)`; also used by `expect` |
| `assert(cond, msg)`, `assert_eq(a, b)`, `assert_throws(fn)` | Checks, for tests |
| `exit(code)`, `panic(msg)` | Stop the program |
| `IOError("msg")`, `ValueError(...)`, ... | Make an error value to `throw` |

## String methods

`len length upper lower trim trim_start trim_end split words lines chars contains starts_with ends_with replace
replace_first find index_of repeat reverse is_empty is_blank is_number to_int to_float to_path to_sym pad_left
pad_right center capitalize title substring slice matches find_all regex_replace format count bytes sha256 json
first last`

`'{name} has {n}'.format(name: "x", n: 3)` fills in named holes (use a raw `'...'` string so the holes aren't
filled straight away). `"text"[1:3]` slices, `"text"[-1]` is the last character.

## Number methods

`abs round(digits) floor ceil clamp(lo, hi) to_int to_float to_dec hex bin is_even is_odd sqrt pow(n) format(fmt)
times { } upto(n) { }`, and units: `5.sec`, `200.ms`, `10.frames`, `2.min`, `1.hr`, `3.day`.

## json

```rbis
let data = json.parse('{"name": "rbi", "tags": ["a"]}')
data.name                                   // "rbi"
json.stringify(data, pretty: true)
json.read(p"config.json")                   // parse a file
json.write(p"config.json", data)            // write a file (pretty by default)
```

Objects become tables, arrays become lists, whole numbers become `Int`. Structs and class objects write their
public fields.

## http

```rbis
let res = http.get("https://api.github.com/repos/Edx-X11/RBIScript", headers: {Accept: "application/json"})
if res.ok { print(res.json().stargazers_count) }
http.post(url, json: {name: "rbi"})         // also body: "text", timeout: 10.sec, check: true
http.download(url, p"~/Downloads/file.zip") // saved via a .part file
```

A response has `.status`, `.ok`, `.body`, `.headers`, `.url` and `.json()`. Network failures are `HttpError`s;
`check: true` also makes a non-2xx status one.

## time

`time.now()` (ISO 8601), `time.ms()`, `time.stamp()` (Unix seconds), `time.today()`, `time.format("yyyy-MM-dd HH:mm")`,
`time.since(start_ms)`, `time.measure(() => work())` (how long it took), `time.weekday()`, `time.hour()`,
`time.sleep(d)`.

## math

`math.pi e tau inf nan`, `sqrt pow floor ceil round abs min max clamp sin cos tan atan2 hypot log log10 exp lerp`,
`math.random()` (0 to 1) and `math.rand_int(lo, hi)` (both ends included).

## term

```rbis-fragment
if term.confirm("Install the NVIDIA driver?") { ... }      // [Y/n]; RBIS_YES=1 answers yes
let de = term.choose("Desktop?", ["KDE Plasma", "GNOME", "Hyprland"])
let token = term.password("GitHub token: ")                 // not echoed
let bar = term.progress(10, label: "Installing")
for i in 1..10 { bar.tick() }
bar.done()
term.bold("x")  term.dim("x")  term.italic("x")  term.underline("x")  term.clear()  term.width()
```

## events

Named events between parts of a program, and from the system. See [[Behaviors, scripts and views|Behaviors-Views-and-States]].

```rbis
events.on(:deploy_done) { |version| print("deployed {version}") }   // returns a function that stops listening
events.send(:deploy_done, "0.2.1")                                  // delivers now; returns how many got it
let v = events.wait(:deploy_done, timeout: 30.sec)                  // the next one, or null
events.system                                                       // the events the system sends by itself
```

## net

`net.online()`, `net.wait_for_link(timeout: 10.sec)`, `net.local_ip()` and `net.interfaces()` (name, up,
loopback, addresses).

`net.rules #[ ... ]` writes a firewall from a few words. It changes nothing itself: it gives back the nftables file
(`.nft`, to apply with `sudo nft -f file`) and the same rules as ufw commands (`.ufw`), plus `.rules`, `.policy`
and `.ping`.

```rbis
let fw = net.rules #[
    allow ping
    allow 22 from lan                 // tcp unless it says udp
    allow udp 27015..27030            // a range
    allow 8080 from "192.168.1.20"    // an address in quotes
    deny all                          // drop everything else (without it, the rest is allowed)
]
fs.write(p"rbis.nft", fw.nft)
```

Zones are `lan` (the private IPv4 ranges and `fd00::/8`), `local` and `any`; `deny (proto)? (ports...) from? zone`
blocks ports. Ports outside 1-65535, other protocols and unknown zones are `ValueError`s.

## env

`env.get(name, default)`, `env.set(name, value)`, `env.has(name)`, `env.all()`. `$NAME` reads one directly.

## ai

Ask a language model, let it call your functions, and pull structured data out of text. **It's off until you turn
it on**, and nothing is sent anywhere until a script calls it:

| Turn it on with | |
| --- | --- |
| `ai.use(:anthropic)` and `ANTHROPIC_API_KEY` | Claude (the default model is `claude-haiku-5-5`; `model:` picks another) |
| `ai.use(:openai, model: "...")` and `OPENAI_API_KEY` | OpenAI, or any OpenAI-compatible server with `url:` (LM Studio, vLLM...) |
| `ai.use(:ollama, model: "llama3.2")` | A model on this computer, through Ollama: nothing leaves the machine |
| `ai.mock(["a reply", ...])` | Made-up replies, for tests |

The same choices work from the environment: `RBIS_AI` (`anthropic`, `openai`, `ollama` or `off`), `RBIS_AI_MODEL`
and `RBIS_AI_URL`. With an `ANTHROPIC_API_KEY` or `OPENAI_API_KEY` set and nothing else said, that service is used.

```rbis
print(ai.ask("Say hello in Scots.", system: "Be brief."))

// tools: functions the model may call, with what they do
@tool("Gets the weather for a city, in Celsius.")
fn weather_for(city: String) => weather.now(city)

print(ai.ask("Do I need a coat in Glasgow today?", tools: [weather_for]))   // or tools: :all

// structured data: a struct (or an example table) says the shape
struct Contact { name: String, email: String?, city: String? }
let c = ai.extract("Maddie, matt@etworks.xyz, lives in Glasgow", as: Contact)

// a conversation
let chat = ai.chat(system: "You help with Arch Linux.")
chat.say("How do I find which package owns a file?")
chat.say("And for a file that isn't installed?")
```

`ai.status()` says what's on. `ai.requests()` lists what was sent (handy with `ai.mock` in tests). Errors are
`AIError`s with a reason that says what to fix (no key, a key that was turned down, a rate limit, no model named).
A tool's parameters become its schema from their types (`Int` → integer, `List<String>` → an array of strings,
`"a" | "b"` → a choice); its answer goes back to the model as text or JSON, and an error in a tool goes back as an
error message so the model can try something else. A model gets ten rounds of tool calls per question at most.

## rules

The `rule "..." when ... { }` blocks in the program (see Behaviors, Views and States): `list()`, `on(name)`,
`off(name)`, `fired(name)` and `check()`.

## ui

`ui.render #[ ... ]` draws view pieces as text (like `render`), and `ui.build #[ ... ]` gives them back as a
`VStack`:

```rbis
ui.render #[
    title "RBI settings"
    text "Glasgow, 7 °C" sky
    row [
        button "Save" { print("saved") }
        button "Cancel" { }
    ]
    toggle "Wi-Fi" (wifi) { |on| wifi = on }
    progress 0.6
    divider
]
```

Its phrases: `title`, `text "..." colour?`, `button "..." {code}`, `toggle "..." (on) {code}?`,
`progress value of? total?`, `row [...]`, `column [...]`, `divider`, `spacer` (`ui.phrases()` lists them).

