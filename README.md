<div align="center">

<img src="docs/brand/edx-logo.png" alt="E_DX logo" width="96">

# RBIScript

**The RBIndustries scripting language**

*Python's ease, C# and Java's structure, shell-first.*

[![Java 21](https://img.shields.io/badge/Java-21-e7a3ad?style=for-the-badge&labelColor=160c12)](https://adoptium.net/)
[![Build](https://img.shields.io/github/actions/workflow/status/Edx-X11/RBIScript/ci.yml?branch=main&style=for-the-badge&label=build&labelColor=160c12&color=8fd6a5)](https://github.com/Edx-X11/RBIScript/actions/workflows/ci.yml)
[![Dependencies](https://img.shields.io/badge/runtime%20dependencies-0-8cb0e8?style=for-the-badge&labelColor=160c12)](pom.xml)
[![Licence](https://img.shields.io/badge/licence-MIT-b9a0f0?style=for-the-badge&labelColor=160c12)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Edx-X11/RBIScript?style=for-the-badge&labelColor=160c12&color=f0a359&label=latest)](https://github.com/Edx-X11/RBIScript/releases/latest)
[![Website](https://img.shields.io/badge/website-script.etworks.xyz-f3c1c9?style=for-the-badge&labelColor=160c12)](https://script.etworks.xyz/)

</div>

---

RBIScript (`.rbis`) is a scripting language for installers, system tools and everyday automation, made for
RBI OS and everything around it. It reads like Python, is structured like C# and Java, runs shell commands as
easily as bash (with real error handling), and has `.rbicrate`, EDX Live Weather, baafetch and E_DX Rose built in.
One dependency-free `rbis.jar`, on Linux, Windows and macOS.

```rbis
#!/usr/bin/env rbis
import sys.pkg
import rbi.rose

fn install_all(list<string> pkgs, bool aur = false): int {
    var failed = 0
    for name in pkgs {
        print(rose.pink($"→ installing {name}"))
        pkg.install(name, aur: aur) or {
            print(rose.red("  skipped {name}: {error.message}"))
            failed += 1
        }
    }
    return failed
}

var gpu = `lspci | grep -i vga`.out          // backticks capture a command
if gpu.contains("NVIDIA") {
    $ sudo pacman -S --needed nvidia-open     // `$` runs it live, and stops if it fails
}

let bad = install_all(["steam", "alcom-bin"], aur: true)
print(bad == 0 ? "All done ✿" : $"{bad} package(s) need a look")
```

## Contents

- [Install](#install)
- [A taste of the language](#a-taste-of-the-language)
- [What's built in](#whats-built-in)
- [Project layout](#project-layout)
- [Building and testing](#building-and-testing)
- [Roadmap](#roadmap)
- [Licence](#licence)

## Install

You need Java 21 (`sudo pacman -S jre21-openjdk`, `winget install EclipseAdoptium.Temurin.21.JDK`, or
[adoptium.net](https://adoptium.net/)).

```sh
# Linux and macOS
curl -fsSL https://script.etworks.xyz/install.sh | sh
```

```powershell
# Windows (PowerShell)
irm https://script.etworks.xyz/install.ps1 | iex
```

Every download is checked against the release's SHA-256 sums. Or grab `rbis.jar` from
[Releases](https://github.com/Edx-X11/RBIScript/releases) and run `java -jar rbis.jar`.

Then: `rbis hello.rbis` runs a script, `rbis` opens the interactive prompt, `rbis check` finds mistakes without
running anything, `rbis fmt` lays your files out tidily and `rbis test` runs your tests. Full guide: **[Getting started](https://script.etworks.xyz/getting-started.html)**.

## A taste of the language

```rbis
// Types are optional, and both styles work
let id = 101                       // can't change
var score: Int = 0                 // can change, stays an Int
int lives = 3                      // C#/Java style
type HumanBPM = Int in 25..240     // range types: 900 is a RangeError

// Functions, lambdas, pipelines
fn greet(String user, bool excited = false) => excited ? "HELLO, {user.upper()}!" : "Hello, {user}."
let avg = samples |> where(_ < 100) |> avg() |> round()
let squares = [x * x for x in 1..10 if x % 2 == 0]

// Enums and match
enum Net { Up(ip: String), Down, Failed(code: Int) }
match state {
    Up(ip) => print("online at {ip}"),
    Failed(404) => print("not found"),
    _ => print("reconnecting")
}

// Errors without the mess
let cfg = read_config("app.json") or { Config.default() }

// Concurrency
let [a, b] = await [spawn http.get(url1), spawn http.get(url2)]
after 5.sec => print("later")

// Units and exact decimals
steps += 1_000<steps>
let dose: dec = 12.50d + 0.25d     // exactly 12.75
```

Plus structs, classes with C#-style properties, interfaces (named or by shape), Lua tables, Go channels, Lua
coroutines, Ruby blocks and symbols, null safety (`?.`, `??`), `defer`, `using`, Tcl-style `expect` for interactive
installers, Janet-style `peg { }` parsers, Erlang-style supervisors, Papyrus-style `script`s woken by timers and
system events, Udon-inspired `behavior`s, WitcherScript-style class `state`s and SwiftUI-style `view`s.
**[The language guide](https://script.etworks.xyz/language.html)** has all of it.

## What's built in

| Module | What it does |
| --- | --- |
| `sys`, `sh`, `env` | The machine, commands (quoted safely), environment variables, processes |
| `events`, `net` | Named events (and power, battery and network events from the system), network links, `net.rules #[...]` firewalls |
| `pkg` | Install software: pacman with yay/paru for the AUR, apt, dnf, zypper, apk, brew, winget, flatpak |
| `hw` | GPU, CPU, RAM, audio, VR headsets, CPU temperature |
| `fs`, `json`, `http` | Files and paths (`p"~/x" / "y"`), JSON, web requests and downloads |
| `time`, `math`, `term` | Clocks and timing, maths, questions, menus and progress bars |
| `ui` | View pieces from a `#[ ]` block: `ui.render #[ title "Hi"  button "OK" { } ]` |
| `ai`, `rules`, `sys.state` | Ask a language model (off until you turn it on), the program's `rule`s, saved `@persist` values |
| `rbi.rose` | [E_DX Rose](https://github.com/Edx-X11/E_DX-Rose) colours for terminal text |
| `rbi.crate` | Pack, verify and unpack [`.rbicrate`](https://github.com/Edx-X11/rbicrate) archives |
| `rbi.weather` | Live weather from EDX Live Weather (the VRChat board's data) |
| `rbi.baafetch` | gromfetch, RBIndustries edition |

## Project layout

```
src/main/java/xyz/etworks/rbiscript/
  lang/          lexer, parser, syntax tree, types as written
  runtime/       interpreter, values, type checks, shell, errors
  lib/           the standard library and the RBI modules
  Main.java      the rbis command · Repl.java · TestRunner.java
tests/           the language's own tests (.rbis + .out/.err)
examples/        tour, Arch setup, weather, baafetch, crate backups, events, battery watcher, log parsing, views
docs/            rbiscript.ebnf (the grammar) and the design notes
wiki/            the guide (also the website's pages)
editors/vscode/  the VS Code extension
dist/            launchers and installers
site/            the website builder
```

## Building and testing

```sh
mvn -B verify                                   # builds target/rbis.jar and runs every test
java -jar target/rbis.jar examples/tour.rbis
```

CI builds and tests every push. Every change to `main` that touches the code becomes a
[release](https://github.com/Edx-X11/RBIScript/releases) with `rbis.jar`, the launchers, the VS Code extension and
SHA-256 sums; the [website](https://script.etworks.xyz/) and the [wiki](https://github.com/Edx-X11/RBIScript/wiki)
update from `wiki/` automatically.

## Roadmap

Done lately: services, fuzzing, views in windows, the `ai` module, `@persist` and grains, `select` queries, `pre(x)`,
rules, Rebol-style dialects, capabilities (`rbis --sandbox`, `cap.read(...)`), Nix-style `with env(...)` and Roc-style
platforms, native code (`extern "c" fn`, memory, `layout`s), `asm!` and eBPF kernel hooks: the whole ideas list.
`rbis new`, `rbis watch`, `rbis explain` and `rbis doctor` make getting going easier. And `rbis build` compiles
RBIScript into a kernel that boots through Limine on UEFI and BIOS, with Secure Boot signing. The [roadmap](https://script.etworks.xyz/roadmap.html) lists
everything and what works today.

## Licence

[MIT](LICENSE). Made by Maddie/Matta (E_DX) for RBIndustries. Questions and ideas: [open an issue](https://github.com/Edx-X11/RBIScript/issues).
