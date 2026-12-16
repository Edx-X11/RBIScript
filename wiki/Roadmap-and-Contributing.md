# Roadmap and contributing

## In 0.1 (works today)

- The language: gradual types in both styles, structs, classes with properties and `priv`, interfaces (named and by
  shape), enums and `match`, unions, literal and range types, `T?`, `T!E` with `?` and `or`, lambdas, `_`
  placeholders, comprehensions, `|>` pipelines, tuples, unpacking, Lua tables, symbols, units, exact decimals,
  `defer`, `using`, imports of modules and files
- Shell: `$` lines, backticks, safe quoting, `expect`, packages (pacman/AUR and others), hardware, processes, `@sysfs`
- Concurrency: `spawn`/`await`, channels, coroutines, `after`
- Behaviors (local simulator), text-drawn views, class `state`s, `@wrap`
- RBI modules: rose, crate (.rbicrate v1.0), weather, baafetch
- Tools: the prompt, `rbis check`, `rbis test` with `test`/`bench` blocks, friendly errors, the VS Code extension

## Planned

These came from E_DX's ideas list. They're **not in rbis yet**; this is the order they're likely to arrive.

**Next**
- `rbi script file.rbis`: run RBIScript from inside rbi.jar
- An AUR package (`rbiscript-bin`) and the VS Code extension on Open VSX
- PEG grammars, Janet-style: `peg { bpm: capture(digits), ... }`
- Papyrus-style `script` blocks with `register_timer` and `register_event`
- `supervisor` blocks that restart crashed tasks, Erlang-style
- A language server (completion, go-to-definition, errors as you type)

**Later**
- Compile `behavior` blocks to UdonSharp for real VRChat worlds (and RBI-UnX-WorldTools)
- A graphical view renderer for RBI OS apps
- `service` blocks that become systemd units and udev rules
- Rebol-style dialects (`ui.render [...]`, `os.net.rules [...]`) and SQL-like `select ... from ... where`
- Lucid-style `pre(x)` signals and Inform-style `rule "..." when ... { }`
- Capabilities (`cap<ReadOnly, "/var/health">`), Roc-style platforms and Nix-style `with env(packages: [...])`
- `fuzz` blocks, state snapshots and Orleans-style `grain` actors
- An opt-in AI module (`ask claude { }`, `@tool`, `~=`, local models): needs keys or models, so never on by default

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
