# RBIScript

RBIScript (`.rbis`) is a scripting language for installers, system tools and automation. It reads like Python, is
built like C# and Java, and runs shell commands as easily as Bash, with real error handling, safe quoting and a
sandbox for scripts you didn't write. `.rbicrate` archives, EDX Live Weather, baafetch and E_DX Rose colours come
built in. It's free (MIT) and runs on Linux, Windows and macOS with Java 21.

```rbis
#!/usr/bin/env rbis
import rbi.rose

fn install_all(list<string> pkgs, bool aur = false): int {
    var failed = 0
    for name in pkgs {
        print(rose.pink("→ installing {name}"))
        pkg.install(name, aur: aur) or { failed += 1 }
    }
    return failed
}

if hw.gpu()?.vendor == "nvidia" {
    $ sudo pacman -S --needed nvidia-open
}
print(install_all(["steam", "alcom-bin"], aur: true) == 0 ? "All done ✿" : "Some need a look")
```

## Learn

| Page | What's in it |
| --- | --- |
| [[Getting Started]] | Install it, run your first script, use the prompt, set up your editor |
| [[Tutorial]] | Build a complete tool in 13 short chapters, from `print` to services and sandboxing |
| [[Coming from Other Languages]] | RBIScript side by side with Python, Bash, C#, Java and JavaScript |
| [[Cookbook]] | 30+ short, complete recipes: backups, Arch setup, drivers, logs, web APIs, Discord, VRChat |

## Reference

| Page | What's in it |
| --- | --- |
| [[Language Guide]] | Every part of the language: types, functions, classes, enums, queries, dialects, native code |
| [[Shell and System]] | Commands, packages, hardware, files, services, environments, capabilities, platforms |
| [[Standard Library]] | Built-in functions and modules: strings, lists, json, http, time, term, ai, ui, rules |
| [[RBI Modules]] | rose, crate, weather and baafetch |
| [[Behaviors Views and States]] | Event-driven code, supervisors, views and windows, states, grains, rules |
| [[Errors and Testing]] | Errors, `try`, `or`, `?`, and `rbis test` with test, fuzz and bench blocks |
| [[CLI Reference]] | Every `rbis` command, option, environment variable and exit code |

## Project

| Page | What's in it |
| --- | --- |
| [[FAQ and Troubleshooting]] | Common questions, and fixes for common problems |
| [[Grammar and Internals]] | The grammar, and how the interpreter is built |
| [[Roadmap and Contributing]] | What works, what's left, and how to help |

The [website](https://script.etworks.xyz/) has the same pages with search, plus every example program. Every code
block on these pages is checked against the language on every change.

## What's in the box

- **One small download**: `rbis.jar` (no dependencies) plus a launcher, for Linux, Windows and macOS.
- **A friendly language**: gradual types (`let x: Int` or `int x`), structs, classes, enums with `match`, interfaces,
  lambdas, comprehensions, `|>` pipelines, SQL-like `select` queries, ranges, units (`5.sec`, `12.gb`), exact
  decimals and null safety.
- **Shell first**: `$ cmd` lines stop when they fail; `` `cmd` `` captures `.out`, `.err` and `.code`; `{values}`
  are quoted for you, so spaces and quotes can't break a command or sneak another in.
- **Safe by choice**: `rbis --sandbox` and `--allow-...`, `with caps(...)`, capability values and Roc-style
  platforms let you run code you didn't write with only the access it needs.
- **Concurrency**: `spawn`, `await`, channels, coroutines, `after 5.sec => ...`, Erlang-style supervisors, grains.
- **Event-driven**: Udon-style behaviors, Papyrus-style scripts, system events (power, network, USB, VR headsets),
  Inform-style rules, Lucid's `pre(x)`, and `service` blocks that install as real services.
- **Little languages**: Janet-style `peg { }` grammars and Rebol-style dialects (`net.rules #[allow 22 from lan]`).
- **Native code**: `extern "c" fn` calls, C-style `layout`s, real x86-64 `asm!` and eBPF `@kernel_hook`s, all
  checked so mistakes are errors, not crashes.
- **Bare metal**: `rbis build` compiles RBIScript into a kernel that boots on a real PC through Limine (UEFI or BIOS),
  ready for Secure Boot.
- **Tooling**: `rbis new` project templates, `rbis watch`, `rbis explain`, `rbis doctor`, an interactive prompt,
  `rbis check`, `rbis test`, friendly errors that point at the exact spot, a language server and a VS Code extension.
