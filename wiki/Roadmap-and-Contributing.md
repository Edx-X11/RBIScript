# Roadmap and contributing

## Works today

- The language: gradual types in both styles, structs, classes with properties and `priv`, interfaces (named and by
  shape), enums and `match`, unions, literal and range types, `T?`, `T!E` with `?` and `or`, lambdas, `_`
  placeholders, comprehensions, `|>` pipelines, tuples, unpacking, Lua tables, symbols, units, exact decimals,
  `defer`, `using`, imports of modules and files
- Shell: `$` lines, backticks, safe quoting, `expect`, packages (pacman/AUR and others), hardware, processes, `@sysfs`
- Concurrency: `spawn`/`await`, channels, coroutines, `after`, all taking fair turns
- `service` blocks (systemd and udev, Windows scheduled tasks, macOS LaunchAgents), `fuzz` blocks, and views in
  real windows (`show()`) or pictures (`snapshot()`)
- Udon-inspired behaviors (events by name, `@synced` + `sync()`, ownership), Papyrus-style `script`s with timers and
  system events (power, network, USB, VR headsets, disk space), Erlang-style `supervisor`s with three
  strategies, `fs.watch`, text-drawn views, class `state`s, `@wrap`
- Janet-style `peg { }` grammars
- RBI modules: rose, crate (.rbicrate v1.0), weather, baafetch
- Tools: the prompt, `rbis check`, `rbis test` with `test`/`bench`/`fuzz` blocks, friendly errors, the language server
  (`rbis lsp`) and the VS Code extension that uses it, the Arch `PKGBUILD`, and `rbi script` in the RBIndustries
  Archive tool

## Planned

These came from E_DX's ideas list. They're **not in rbis yet**; this is the order they're likely to arrive.

**Next**
- An opt-in AI module (`ask claude { }`, `@tool`, local models): needs keys or models, so never on by default
- State snapshots (`snapshot()` / `restore()` of a running script's state) and Orleans-style `grain` actors

**Later**
- Rebol-style dialects (`ui.render [...]`, `os.net.rules [...]`) and SQL-like `select ... from ... where`
- Lucid-style `pre(x)` signals and Inform-style `rule "..." when ... { }`
- Capabilities (`cap<ReadOnly, "/var/health">`), Roc-style platforms and Nix-style `with env(packages: [...])`

**Needs a native target** (rbis runs on the JVM): real `unsafe` memory access, `asm!`, `#include` / `C.` calls,
bit `layout`s at fixed addresses and eBPF `@kernel_hook`s. They already parse where noted, so code can be written
and checked now.

## Contributing

- **Found a problem?** [Open an issue](https://github.com/Edx-X11/RBIScript/issues) with the script (or the
  smallest part of it that goes wrong) and the full error.
- **Have an idea?** Open an issue describing what you'd write and what it should do.
- **Sending code?** Fork, make a branch, add a test under `tests/` (a `.rbis` with a `.out` or `.err`, or `test`
  blocks), run `mvn -B verify`, and open a pull request.

RBIScript is MIT licensed, by Maddie/Matta (E_DX) for RBIndustries.
