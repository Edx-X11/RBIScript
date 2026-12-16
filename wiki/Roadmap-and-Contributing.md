# Roadmap and contributing

## Works today

- The language: gradual types in both styles, structs, classes with properties and `priv`, interfaces (named and by
  shape), enums and `match`, unions, literal and range types, `T?`, `T!E` with `?` and `or`, lambdas, `_`
  placeholders, comprehensions, `|>` pipelines, tuples, unpacking, Lua tables, symbols, units, exact decimals,
  `defer`, `using`, imports of modules and files
- Shell: `$` lines, backticks, safe quoting, `expect`, packages (pacman/AUR and others), hardware, processes, `@sysfs`
- Concurrency: `spawn`/`await`, channels, coroutines, `after`, all taking fair turns
- The opt-in `ai` module (Anthropic, OpenAI-compatible servers, Ollama; `@tool` functions, `ai.extract`), `@persist`
  values and `sys.state` snapshots, Orleans-style `grain`s
- `service` blocks (systemd and udev, Windows scheduled tasks, macOS LaunchAgents), `fuzz` blocks, and views in
  real windows (`show()`) or pictures (`snapshot()`)
- Udon-inspired behaviors (events by name, `@synced` + `sync()`, ownership), Papyrus-style `script`s with timers and
  system events (power, network, USB, VR headsets, disk space), Erlang-style `supervisor`s with three
  strategies, `fs.watch`, text-drawn views, class `state`s, `@wrap`
- Capabilities: `rbis --sandbox`, `--allow-read/write/run/net/env`, `with caps(...) { }` and capability values
  (`cap.read(...)`, `cap<Read, "/var/health">`)
- Nix-style `with env(packages: [...]) { }` and Roc-style `platform`s and `app`s
- Native code: `extern "c" fn` C calls, real memory in `unsafe` (`mem.alloc`, `*p`, `p[i]`, pointer arithmetic) and
  `layout`s with bit fields, all bounds-checked
- Rebol-style `dialect`s and `#[ ]` blocks, with `net.rules` (nftables and ufw) and `ui.render` built in
- SQL-like `select ... from ... where` queries (with `group by`, `having`, `order by`, `limit`), Lucid-style `pre(x)`
  and Inform-style `rule "..." when ... { }`
- Janet-style `peg { }` grammars
- RBI modules: rose, crate (.rbicrate v1.0), weather, baafetch
- Tools: the prompt, `rbis check`, `rbis test` with `test`/`bench`/`fuzz` blocks, friendly errors, the language server
  (`rbis lsp`) and the VS Code extension that uses it, the Arch `PKGBUILD`, and `rbi script` in the RBIndustries
  Archive tool

## Planned

Everything from E_DX's ideas list is in except what needs RBIScript compiled to machine code: `asm!`, eBPF
`@kernel_hook`s, reading C headers with `#include` (declare functions with `extern` instead), and layouts at fixed
hardware addresses (a program on an operating system can't reach those). `asm!` and `@kernel_hook` already parse,
so code can be written and checked now.

## Contributing

- **Found a problem?** [Open an issue](https://github.com/Edx-X11/RBIScript/issues) with the script (or the
  smallest part of it that goes wrong) and the full error.
- **Have an idea?** Open an issue describing what you'd write and what it should do.
- **Sending code?** Fork, make a branch, add a test under `tests/` (a `.rbis` with a `.out` or `.err`, or `test`
  blocks), run `mvn -B verify`, and open a pull request.

RBIScript is MIT licensed, by Maddie/Matta (E_DX) for RBIndustries.
