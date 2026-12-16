# Changelog

Releases are numbered `<series>.<build>`; the series is `revision` in `pom.xml`. Every release is on the
[releases page](https://github.com/Edx-X11/RBIScript/releases).

## 0.2

- **PEG grammars**, Janet-style: `peg { name: capture(digits), space, "bpm" }` with `match`, `test`, `find`,
  `find_all` and `replace`.
- **Scripts**, Papyrus-style: `script` blocks start where they're written, with `on init`, `register_timer` /
  `on timer`, `register_event` / `on event(:name)` and `@prop`.
- **Events**: the `events` module (`send`, `on`, `wait`), plus power, battery and network events from the system.
- **Supervisors**, Erlang-style: restart failed tasks with backoff, up to `max_restarts` within `within`.
- **net** module: `online`, `wait_for_link`, `local_ip`, `interfaces`.
- **Behaviors take ideas from Udon without being tied to VRChat**: `sync()` now hands the changed `@synced` fields
  to `observe` callbacks, ownership is per task (`take_ownership` in a spawned task), and `@networked` methods can
  be sent by name with `emit`.
- `on event => expression` handlers; a timer cancelled while starting no longer ends the program early.

## 0.1 (first series)

The first version of RBIScript.

- **Language**: gradual typing in both styles (`let x: Int` and `int x`), structs and `impl`, classes with C#-style
  properties, `priv`, inheritance and `super`, interfaces (named and structural), enums with data and `match`
  (guards, ranges, or-patterns, list patterns), union, literal and range types, nullable types, `T!E` results with
  `?` and `or { }` fallbacks, lambdas, Ruby blocks, `_` placeholders, comprehensions, `|>` pipelines, tuples and
  unpacking, Lua tables, symbols, units of measure, exact decimals (`12.50d`), `defer`, `using`, postfix
  `if`/`unless`, file and module imports, `fn main`.
- **Shell**: `$` lines that fail fast, backtick results, values quoted safely (also inside quotes), `expect` blocks.
- **Concurrency**: `spawn`/`await`, channels, coroutines, `after` timers, all on virtual threads.
- **Engines**: `behavior` blocks with events, `on_change` and `@synced`; text-drawn `view`s with
  `press`; class `state`s with enter/exit; `@wrap`; `@sysfs` variables.
- **Library**: sys, sh, env, pkg (pacman + AUR, apt, dnf, zypper, apk, brew, winget, flatpak), hw (GPU, CPU, RAM,
  audio, VR headsets), processes, fs, json, http, time, math, term, and the RBI modules rose, crate (.rbicrate v1.0,
  checked against the reference library), weather (EDX Live Weather) and baafetch.
- **Tools**: the interactive prompt, `rbis check`, `rbis test` with `test`/`bench` blocks and `.out`/`.err` files,
  friendly errors with exact carets, `--dry-run`, a VS Code extension, installers for Linux, macOS and Windows.
