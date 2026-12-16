# Tutorial: build a real tool

This tutorial builds one program from nothing: **rbi-doctor**, a check-up for your computer. By the end it looks at
disk space, memory and your graphics card, checks the programs you rely on are installed, writes a report you can
keep, has its own tests, runs by itself every day as a service, and can be handed to a friend who runs it in a
sandbox. Every chapter adds one idea and ends with something that works.

You need `rbis` installed ([[Getting Started]]) and a text editor. VS Code with the RBIScript extension is the
comfiest, because it shows mistakes as you type. Make a folder for the project:

```sh
mkdir rbi-doctor && cd rbi-doctor
```

Each chapter takes about ten minutes. If you get stuck, every error rbis prints points at the exact spot and says
what to do; read it from the top.

| Chapter | You'll learn |
| --- | --- |
| [1. Hello](#1-hello) | running a script, `print`, the prompt |
| [2. Values and variables](#2-values-and-variables) | numbers, strings, `let` and `var`, types |
| [3. Making decisions](#3-making-decisions) | `if`, `match`, `?:`, `??` |
| [4. Functions](#4-functions) | `fn`, parameters, defaults, lambdas |
| [5. Lists, tables and loops](#5-lists-tables-and-loops) | collections, `for`, comprehensions, `select` |
| [6. Asking the computer](#6-asking-the-computer) | `sys`, `hw`, shell commands, units |
| [7. When things go wrong](#7-when-things-go-wrong) | errors, `try`, `or`, `?` |
| [8. Files and JSON](#8-files-and-json) | paths, reading and writing, reports |
| [9. Structs and classes](#9-structs-and-classes) | modelling the checks properly |
| [10. A proper command](#10-a-proper-command) | arguments, `main`, colours |
| [11. Tests](#11-tests) | `test` blocks, `rbis test`, fuzzing |
| [12. Running by itself](#12-running-by-itself) | `service` blocks, timers, events |
| [13. Sharing it safely](#13-sharing-it-safely) | `--sandbox`, capabilities |
| [Where next](#where-next) | the rest of the language |

## 1. Hello

Make a file called `doctor.rbis`:

```rbis
#!/usr/bin/env rbis
print("rbi-doctor is awake")
```

Run it:

```sh
rbis doctor.rbis
```

It prints `rbi-doctor is awake`. The first line (`#!/usr/bin/env rbis`) lets Linux and macOS run the file directly
once it's executable (`chmod +x doctor.rbis`, then `./doctor.rbis`); rbis itself ignores it.

### Try things in the prompt

Run `rbis` with nothing after it. That's the **prompt**: type a line, press Enter, see the answer. It's the quickest
way to try something before putting it in a file.

```text
rbis› 2 + 2
4
rbis› "doctor".upper()
"DOCTOR"
rbis› [1, 2, 3].map(x => x * 10)
[10, 20, 30]
rbis› :quit
```

`:help` lists the prompt's own commands, `:vars` shows what you've made and `:load doctor.rbis` runs a file into the
prompt so you can poke at it.

> **What you learned:** a script is a `.rbis` file run with `rbis file.rbis`; the prompt tries code instantly.

## 2. Values and variables

A doctor needs some facts to work with. Replace `doctor.rbis` with:

```rbis
let name = "rbi-doctor"           // let: this never changes
var checks_run = 0                // var: this can change
let version = 1.0
let healthy = true

checks_run = checks_run + 1
checks_run += 1                   // the same, shorter

print(name, "version", version)
print("checks so far: {checks_run}")      // {...} puts a value inside a string
print("healthy?", healthy)
```

Every value has a type: `"rbi-doctor"` is a `String`, `0` an `Int`, `1.0` a `Float`, `true` a `Bool`. You can write
the type yourself when you want rbis to hold you to it, in either of two styles:

```rbis
let limit: Int = 90               // the Python / TypeScript way
int warn_at = 80                  // the C# / Java way: this one is a var
let label: String = "disk"
```

Now `limit = "lots"` is an error before anything goes wrong, and so is changing `label` (it's a `let`). Leaving
types out is fine too; RBIScript works out what you meant. Add them where they help a reader.

Numbers can carry **units**, which is handy for a tool about disks and time:

```rbis
let free = 12.5.gb
let used = 400.mb
print(free + used)                // 12.9 gb
let wait = 1.5.min
print(wait.to(:sec))              // 90.0 sec
```

> **What you learned:** `let` for values that stay, `var` for ones that change, optional types in two styles,
> `{...}` inside strings, and units.

## 3. Making decisions

A check-up is mostly decisions. Try this:

```rbis
let disk_used_percent = 86

if disk_used_percent > 90 {
    print("disk: nearly full")
} else if disk_used_percent > 80 {
    print("disk: getting full")
} else {
    print("disk: fine")
}

// a short decision in one line
let mood = disk_used_percent > 80 ? "worried" : "relaxed"
print("the doctor is", mood)
```

When there are lots of cases, `match` reads better than a ladder of `if`s. It can match exact values, ranges and
conditions:

```rbis
let percent = 86
let verdict = match percent {
    0..50 => "plenty of room",
    51..80 => "fine",
    81..90 => "getting full",
    _ => "nearly full",           // _ matches anything left
}
print(verdict)
```

Sometimes a value might be missing (`nil`). `??` gives a fallback, and `?.` asks for a field only when there's
something there:

```rbis
let gpu_name = nil
print(gpu_name ?? "no graphics card found")
print(gpu_name?.upper())          // nil, instead of an error
```

> **What you learned:** `if`/`else`, `cond ? a : b`, `match` with ranges and `_`, and `??` / `?.` for missing values.

## 4. Functions

Put each check in a function so it has a name and can be reused:

```rbis
fn verdict(percent: Int): String {
    return match percent {
        0..80 => "fine",
        81..90 => "getting full",
        _ => "nearly full",
    }
}

// a function that's one expression can use =>
fn bar(percent: Int, width: Int = 20) => "#".repeat(percent * width / 100).pad_right(width, ".")

print(verdict(86))
print(bar(86))                    // ##################..
print(bar(86, width: 10))         // named arguments make calls readable
```

`width: Int = 20` gives a **default**, so callers can leave it out. Naming an argument (`width: 10`) is optional
but makes calls clearer.

Functions are values too. A **lambda** is a small nameless function, perfect for passing to another function:

```rbis
let double = x => x * 2
print(double(21))

fn run_twice(f) {
    f()
    f()
}
run_twice(() => print("thump"))
```

> **What you learned:** `fn name(params): Type { }`, `=>` for one-line functions, defaults, named arguments and
> lambdas.

## 5. Lists, tables and loops

A doctor checks many things, so it's time for collections. A **list** holds things in order; a **table** holds
named fields:

```rbis
let tools = ["git", "curl", "steam", "blender"]
let disk = {mount: "/", size_gb: 512, used_gb: 440}

print(tools.len(), tools[0], tools.last())
print(disk.mount, disk.used_gb * 100 / disk.size_gb, "% used")

for tool in tools {
    print("checking", tool)
}

for i, tool in tools {            // with its position
    print(i + 1, tool)
}
```

Lists have a method for almost anything: `map`, `filter` (or `where`), `sort_by`, `sum`, `any`, `all`, `group_by`
and many more ([[Standard Library]]). **Comprehensions** build a list in one go:

```rbis
let sizes = [512, 1024, 256]
let big = [s for s in sizes if s >= 512]
print(big, sizes.sum(), sizes.max())
```

When you're asking questions of a list of tables, a **query** reads like a sentence:

```rbis
let disks = [
    {mount: "/", used: 88},
    {mount: "/home", used: 45},
    {mount: "/games", used: 93},
]
let worrying = select d.mount from d in disks where d.used > 80 order by d.used desc
print(worrying)                   // ["/games", "/"]
```

> **What you learned:** lists, tables, `for` (with an index), list methods, comprehensions and `select` queries.

## 6. Asking the computer

Now for real facts. The `sys` and `hw` modules describe the machine, and shell commands fill in the rest:

```rbis
print("system:", sys.os, sys.arch, "with", sys.cpu_count, "cores")
print("you are", sys.user, "on", sys.hostname())

let gpu = hw.gpu()
print("graphics:", gpu?.name ?? "none found")

let ram = hw.ram()
print("memory:", ram)
```

Backticks run a command and capture what it prints; `.out` is the text, `.ok` says whether it worked:

```rbis
let result = `df -h /`
if result.ok {
    print(result.out.lines().last())
}
```

A line starting with `$ ` runs a command and shows its output as it goes. If it fails, the script stops with an
error that says which command failed, so a broken step can't be silently skipped.

```rbis
$ echo "a dollar line runs like a terminal"
```

Values inside `{...}` in a command are **quoted for you**, so a name with spaces or quotes can't break the command
or sneak another one in:

```rbis
let folder = "My Games"
let listing = `ls -d {folder}`        // runs: ls -d 'My Games'
print(listing.ok ? "found it" : "no such folder")
```

Checking whether a program is installed is a one-liner:

```rbis
for tool in ["git", "curl", "definitely-not-installed"] {
    print(tool, sh.has(tool) ? "✓" : "missing")
}
```

> **What you learned:** `sys` and `hw` for facts, `` `cmd` `` to capture, `$ cmd` to run, safe `{...}` quoting,
> and `sh.has`.

## 7. When things go wrong

Real machines are messy: commands fail, files are missing. RBIScript makes the failure path short and clear.

```rbis
// try / catch, by error type
try {
    let text = fs.read("/no/such/file.txt")
    print(text)
} catch (FileNotFound e) {
    print("no file:", e.message)
}

// or { }: a fallback right where it's needed
let kernel = `uname -r`.out or { "unknown" }
print("kernel", kernel.trim())

// throw your own
fn percent(used, total) {
    if total == 0 { throw ValueError("the total can't be 0") }
    return used * 100 / total
}
try { percent(1, 0) } catch (ValueError e) { print("caught:", e.message) }
```

Errors form a family: `FileNotFound` is an `IOError`, which is an `Error`, so `catch (IOError e)` catches all file
problems. `defer` runs something at the end of a function however it ends, which is how you clean up:

```rbis
fn with_temp_file() {
    let f = fs.temp()
    defer fs.delete(f)            // runs when the function ends, even after an error
    fs.write(f, "scratch")
    return fs.read(f)
}
print(with_temp_file())
```

> **What you learned:** `try`/`catch` by type, `or { fallback }`, `throw`, the error family, and `defer`.

## 8. Files and JSON

A check-up you can't keep isn't much use. Paths are values with their own methods, and `/` joins them:

```rbis
let home = fs.home()
let report_dir = fs.temp(dir: true) / "rbi-doctor"
fs.mkdir(report_dir)

let report = report_dir / "today.json"
print(report.name, report.stem, report.ext)     // today.json today json

let data = {
    when: time.today(),
    host: sys.hostname(),
    checks: [
        {name: "disk", ok: true, detail: "45% used"},
        {name: "git", ok: sh.has("git"), detail: "version control"},
    ],
}
json.write(report, data)                         // pretty JSON on disk
let back = json.read(report)
print(back.host == sys.hostname(), back.checks.len())
print(fs.read(report).lines().len(), "lines")
```

`fs.write` writes safely (to a temporary file, then swaps it in), so a crash halfway can't leave half a report.
`fs.list`, `fs.glob("*.json")`, `fs.walk`, `fs.copy` and `fs.move` cover the rest ([[Shell and System]]).

> **What you learned:** paths with `/`, `fs.read`/`fs.write`, `json.write`/`json.read`, and temporary folders.

## 9. Structs and classes

The checks have grown into loose tables. A **struct** gives them a shape rbis can check:

```rbis
struct Finding {
    name: String
    ok: Bool
    detail: String = ""
}

let f = Finding(name: "disk", ok: false, detail: "93% used")
print(f.name, f.ok, f)
```

A **class** bundles data with behaviour. Each check becomes an object that knows how to run itself:

```rbis
struct Finding {
    name: String
    ok: Bool
    detail: String = ""
}

class ToolCheck {
    let tool: String

    init(tool: String) { self.tool = tool }

    fn run(): Finding {
        let found = sh.has(tool)
        return Finding(name: tool, ok: found, detail: found ? "installed" : "not installed")
    }
}

let findings = ["git", "curl"].map(t => ToolCheck(t).run())
for f in findings { print(f.ok ? "✓" : "✗", f.name, "-", f.detail) }
```

When different checks should be usable the same way, an **interface** says what they must have:

```rbis
interface Check {
    fn run(): Bool
}

class AlwaysFine implements Check {
    fn run(): Bool => true
}

fn run_all(checks: List<Check>) => checks.map(c => c.run())
print(run_all([AlwaysFine(), AlwaysFine()]))
```

> **What you learned:** `struct` for shaped data, `class` with `init` and methods, and `interface`s.

## 10. A proper command

Time to put it together as a tool with options. This is the whole of `doctor.rbis` now:

```rbis
#!/usr/bin/env rbis
// rbi-doctor: a check-up for this computer.
//   rbis doctor.rbis              check everything
//   rbis doctor.rbis --json       print the report as JSON
//   rbis doctor.rbis --tools a,b  check these programs too
import rbi.rose

struct Finding {
    name: String
    ok: Bool
    detail: String = ""
}

fn check_disk(): Finding {
    let line = (`df -P /`.out or { "" }).lines().last() ?? ""
    let parts = line.split()                   // split() with nothing splits on spaces
    if parts.len() < 5 { return Finding(name: "disk", ok: true, detail: "couldn't read df") }
    let used = parts[4].trim_end("%").to_int() ?? 0
    return Finding(name: "disk", ok: used < 90, detail: "{used}% of / used")
}

fn check_tool(tool: String) => Finding(name: tool, ok: sh.has(tool), detail: sh.has(tool) ? "installed" : "missing")

fn check_cores() => Finding(name: "cpu", ok: sys.cpu_count >= 2, detail: "{sys.cpu_count} cores")

fn main(args: List<String>) {
    var tools = ["git", "curl"]
    let i = args.index_of("--tools")
    if i != nil and i + 1 < args.len() { tools = tools + args[i + 1].split(",") }

    let findings = [check_disk(), check_cores()] + tools.map(check_tool)

    if args.contains("--json") {
        print(json.stringify(findings.map(f => {name: f.name, ok: f.ok, detail: f.detail}), pretty: true))
        return
    }
    print(rose.pink("rbi-doctor") + rose.dim(" on {sys.hostname()}"))
    for f in findings {
        let mark = f.ok ? rose.green("✓") : rose.red("✗")
        print("  {mark} {f.name.pad_right(8)} {rose.dim(f.detail)}")
    }
    let bad = findings.count(f => !f.ok)
    print(bad == 0 ? rose.green("all well ✿") : rose.gold("{bad} thing(s) to look at"))
}
```

When a file defines `fn main(args)`, rbis calls it after the top of the file has run, with the command-line
arguments. Try it:

```sh
rbis doctor.rbis
rbis doctor.rbis --tools steam,blender
rbis doctor.rbis --json
```

`rbi.rose` colours text in E_DX Rose (`pink`, `green`, `gold`, `red`, `sky`, `dim`...); colours switch off by
themselves when the output isn't a terminal, or with `--no-color`.

> **What you learned:** a complete script with `fn main(args)`, options, structs and coloured output.

## 11. Tests

A tool people rely on needs tests. Put them in the same file or a separate one; `rbis test` finds `test` blocks:

```rbis
fn verdict(percent: Int): String {
    return match percent {
        0..80 => "fine",
        81..90 => "getting full",
        _ => "nearly full",
    }
}

test "verdicts at the edges" {
    assert verdict(0) == "fine"
    assert verdict(80) == "fine"
    assert verdict(81) == "getting full"
    assert verdict(100) == "nearly full"
}

// fuzz: rbis makes up many inputs (leaning on edge cases) and shrinks any failure to the smallest one
fuzz "a verdict is always one of three" (p: Int) {
    let v = verdict(p)
    assert ["fine", "getting full", "nearly full"].contains(v)
}
```

```sh
rbis test doctor.rbis
```

Each `test` reports ✓ or ✗ with the line that failed and the values involved. `bench "name" { }` times code, and a
file next to a script called `name.out` makes `rbis test` compare the script's whole output with it
([[Errors and Testing]]).

> **What you learned:** `test` blocks with `assert`, `fuzz` blocks, and `rbis test`.

## 12. Running by itself

A doctor that only runs when you remember isn't much of a doctor. A `service` block turns code into a real
background service: a systemd unit (and timer) on Linux, a scheduled task on Windows, a LaunchAgent on macOS.
`start:` says when it runs: `:login`, `:boot`, `every(15.min)`, `at("07:30")` or when a USB device is plugged in.

```rbis
service DailyCheckup(start: every(1.day), restart: :on_failure) {
    let free = `df -P /`.out or { "" }
    fs.append(fs.home() / ".rbi-doctor.log", "{time.now()} {free.lines().last() ?? ""}\n")
}
```

```sh
rbis service install doctor.rbis     # shows exactly what it will create, then does it
rbis service status DailyCheckup
rbis service logs DailyCheckup
rbis service remove DailyCheckup
```

Steps that need an administrator are printed for you to run rather than run behind your back. While you're
developing, `rbis doctor.rbis` runs the block in the foreground so you can watch it.

Scripts can also react to the system. This `script` wakes up when the power cable is pulled:

```rbis
script PowerWatch {
    on init { self.register_event(:power_cable_unplugged, :battery_low) }
    on event(:power_cable_unplugged) { print("on battery: skipping the heavy checks") }
    on event(:battery_low) { print("battery low!") }
}
```

> **What you learned:** `service` blocks that start `every(...)`, `rbis service install`, and event-driven `script`s
> ([[Behaviors, scripts and views|Behaviors-Views-and-States]]).

## 13. Sharing it safely

You send `doctor.rbis` to a friend. They don't know you, so they shouldn't have to trust you. RBIScript can run a
script with only the access it needs:

```sh
rbis --sandbox doctor.rbis                                  # nothing: no files, commands, network
rbis --allow-run=df,git,curl doctor.rbis                    # only these programs
```

Anything outside what's allowed stops with a `CapabilityError` saying exactly what was refused and how to allow
it. Inside a script, `with caps(...)` does the same for one block, for example around a plugin:

```rbis
with caps(run: ["df"], read: [fs.home() / ".config/rbi-doctor"]) {
    print(sys.caps.can(:run, "df"), sys.caps.can(:run, "rm"))     // true false
}
```

> **What you learned:** `--sandbox` and `--allow-...` for whole scripts, and `with caps(...)` for blocks
> ([[Shell and System]]).

## Where next

You've used most of the everyday language. From here:

- [[Language Guide]]: everything in depth, including enums, generics, pipelines `|>`, PEG grammars, concurrency
  (`spawn`, channels, supervisors), dialects and native code.
- [[Cookbook]]: short, complete answers to common jobs (installers, backups, logs, web APIs, VRChat helpers).
- [[Shell and System]]: packages, hardware, services, environments and capabilities.
- [[Standard Library]] and [[RBI Modules]]: every built-in module.
- [[CLI Reference]]: every `rbis` command and option.
- [[Coming from Other Languages]]: Python, Bash and C# side by side with RBIScript.
- [[FAQ and Troubleshooting]]: when something doesn't work.

**Exercises** to stretch rbi-doctor further:

1. Add a memory check using `hw.ram()` that warns when less than 2 GB is free.
2. Keep the last 7 JSON reports and print how disk use changed (`select` and `pre(x)` help).
3. Add `rule "disk alarm" when disk_percent > 95 { ... }` so the warning fires the moment it crosses the line.
4. Show the findings in a window: a `view` with one `Text` per finding and `show()`.
5. Turn the checks into a `dialect` so a config file can say `#[ need git curl  warn disk at 85 ]`.
