# Changelog

Releases are numbered `<series>.<build>`; the series is `revision` in `pom.xml`. Every release is on the
[releases page](https://github.com/Edx-X11/RBIScript/releases).

## 0.3

- **Language server**: `rbis lsp` gives editors RBIScript's own errors as you type, completion (keywords,
  built-ins, module members, enum variants, class members, your own names, system events), hover with
  signatures and `//` comments, go-to-definition and an outline. The VS Code extension uses it, still with no
  dependencies; other editors can too (Neovim setup in the guide).
- **Supervisor strategies**: `:one_for_all` and `:rest_for_one` join `:one_for_one`; handles get `.strategy`,
  `.running()` and `.wait(timeout:)`.
- **New system events**: `:usb_added`, `:usb_removed`, `:headset_connected`, `:headset_disconnected` (VIVE,
  Index, Quest, Pimax, Bigscreen) and `:disk_low`.
- **`fs.watch`**: a block runs when files are created, changed or deleted, with quick saves counted once.
- **`hw.usb()`**, and **`hw.vr()`** now works on Windows.
- **`rbi script`**: the RBIndustries Archive tool runs `.rbis` files, through the new `Main.launch`.
- **Stores**: each release can publish the extension to Open VSX and the VS Code Marketplace, and `rbiscript-bin`
  to the AUR, once their secrets are set (see `packaging/README.md`).

### Fixes

- The main script now takes turns with its tasks properly: before, two loops adding to one counter could lose
  updates. Long loops also hand over fairly, so no task can starve another.
- `hw.vr()` mistook STM32 gadgets for Pimax headsets and HTC phones for VIVEs.
- The website now names the new version straight after a release (GitHub's "latest" answer lagged behind).
- The Arch `PKGBUILD` checks the licence's checksum too, and no longer asks for `usbutils`.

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
- **New syntax**: slices with open ends and steps (`xs[2:]`, `xs[::-1]`), table comprehensions
  (`{k: v * 2 for k, v in t}`), chained comparisons (`0 <= x < 10`), interpolated table keys (`{"x{i}": i}`),
  and `or { }` after a `$` line.
- **New methods**: `regex(...)` gets `find`, `match` (with named groups), `replace` and `split`; channels get
  `recv(timeout:)` and `try_recv()`; coroutines get `status`.
- **`rbis -`** runs a script from standard input; plain `rbis` always opens the prompt.

### Fixes (from a full bug hunt)

- Windows: the prompt now shows before you type (it's flushed before every read), and opens in Git Bash, mintty
  and IDE terminals where Java can't see a console. Output follows the console's code page, so text no longer
  turns into `Â·`; the launcher switches the console to UTF-8 while rbis runs.
- `--dry-run` now prints `$` commands instead of running them (it only covered package installs before).
- `xs |> map(f)` and `xs |> filter(f)` called the built-in of the same name and gave `{}`; they now call the
  value's own method. Functions you define still win.
- `$ cmd or { ... }` sent the `or { ... }` to the shell as part of the command.
- `ch.recv(timeout: ...)` ignored the timeout and could wait forever.
- `t?.missing` on a table was an error; it's now `null`, like `t["missing"]`.
- An unknown escape such as `"\d"` quietly became `d`; it's now a clear error pointing to `'...'` strings.
- Calling with a misspelt parameter name said a different parameter was missing; it now names the wrong one and
  suggests the right one (typos with two letters swapped are caught too).
- Calls can nest 10,000 deep (was 2,000).
- `rbis test` no longer counts a file as an extra pass when only its `test` blocks are checks.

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
