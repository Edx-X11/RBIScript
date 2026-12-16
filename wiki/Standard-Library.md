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

```rbis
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

## env

`env.get(name, default)`, `env.set(name, value)`, `env.has(name)`, `env.all()`. `$NAME` reads one directly.
