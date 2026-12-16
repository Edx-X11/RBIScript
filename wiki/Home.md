# RBIScript

RBIScript (`.rbis`) is the RBIndustries scripting language. It reads like Python, is built like C# and Java, and
runs shell commands as easily as bash, with real error handling. `.rbicrate`, EDX Live Weather, baafetch and
E_DX Rose colours come built in.

```rbis
#!/usr/bin/env rbis
import sys.pkg
import rbi.rose

fn install_all(list<string> pkgs, bool aur = false): int {
    var failed = 0
    for name in pkgs {
        print(rose.pink($"→ installing {name}"))
        pkg.install(name, aur: aur) or { failed += 1 }
    }
    return failed
}

if `lspci`.out.contains("NVIDIA") {
    $ sudo pacman -S --needed nvidia-open
}
print(install_all(["steam", "alcom-bin"], aur: true) == 0 ? "All done ✿" : "Some need a look")
```

## What's in the box

- **One small download**: `rbis.jar` (no dependencies) plus a launcher, for Linux, Windows and macOS with Java 21.
- **A friendly language**: gradual types (`let x: Int` or `int x`), structs, classes, enums with `match`, interfaces,
  lambdas, comprehensions, `|>` pipelines, ranges, units of measure, exact decimals and null safety.
- **Shell first**: `$ cmd` lines stop the script when they fail; `` `cmd` `` captures `.out`, `.err` and `.code`;
  `{values}` are quoted for you so spaces and quotes can't break a command.
- **Concurrency**: `spawn`, `await`, Go-style channels, Lua-style coroutines, `after 5.sec => ...` delays and
  Erlang-style supervisors that restart failed tasks.
- **RBI built in**: `rbi.crate` packs and verifies `.rbicrate` files, `rbi.weather` reads EDX Live Weather,
  `rbi.baafetch` shows your machine beside a Baa and `rbi.rose` colours text in E_DX Rose.
- **Event-driven**: ideas from Udon (events by name, `@synced` changes published with `sync()`, ownership),
  Papyrus-style `script`s woken by timers and system events (power, battery, network), and class `state`s.
- **Parsing built in**: Janet-style `peg { }` grammars with named captures instead of unreadable regexes.
- **Tooling**: an interactive prompt, `rbis check`, `rbis test` (with `test "..." { }` blocks), friendly errors that
  point at the exact spot, and a VS Code extension.

## Where to next

- [[Getting Started]]: install it and run your first script
- [[Language Guide]]: everything the language does, with examples
- [[Shell and System]]: commands, packages, hardware and files
- [[Roadmap and Contributing]]: what's planned and how to help
