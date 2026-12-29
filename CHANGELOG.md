# Changelog

Releases are numbered `<series>.<build>`; the series is `revision` in `pom.xml`. Every release is on the
[releases page](https://github.com/Edx-X11/RBIScript/releases).

## 0.14

- **Kernels, files from the boot disk**: `rbis build --iso --module FILE` puts files on the image for Limine to
  load, and `module_count()` and `module_entry(i)` find them. Each is pinned by hash, like the kernel.
- **Kernels, for Ring 3**: `asm!` in `rbis build` knows `ltr`, `sysretq` and `swapgs`, and `.byte` writes any
  other instruction as its bytes. Checked against GNU as, byte for byte.
- **`rbis fmt`**: lays files out the one RBIScript way (four spaces per level, closing brackets under their opening
  line, carried-on lines one level in, tidy blank lines), never touching strings, shell lines or block comments.
  It checks the result has the same tokens before writing anything. `--check` for CI, `--diff` to look first.
- **Format Document** in editors, through the language server.
- The examples are formatted, and CI keeps them that way.

## 0.13

- **`rbis build`: RBIScript with no operating system.** The systems part of the language compiles to x86-64
  machine code: whole numbers, pointers (`as *mut u32`, `*p`, `p[i]`, `p + n`), `layout`s with bit and array fields,
  strings, globals, `reserve(n)` buffers, loops, functions and inline `asm!`. Results follow the interpreter's
  rules (`%` takes the divisor's sign, `and`/`or` give the deciding value).
- **Two targets**: `--target limine` makes a higher-half kernel ELF that Limine boots on UEFI and BIOS, with a
  framebuffer; `--target linux` makes a tiny static Linux program from the same code, to try it without rebooting.
- **Booting**: `--iso` makes a hybrid image with Limine for UEFI and BIOS, `--run` boots it in QEMU (`--uefi` for
  OVMF), and `--asm` writes the assembly.
- **Secure Boot**: `--sign KEY CERT` pins the kernel and config by BLAKE2b hash, enrols the config in Limine's EFI
  loader and signs it, on the disc and in the EFI boot image.
- **The prelude**, in RBIScript: serial output on COM1 (with a timeout, like Linux's boot code), text on the screen in
  RBIScript's own 5×7 font, `put_int`, `put_hex`, `fill_rect`, `memset`, `memcpy`, `halt`; built-ins for
  `outb`/`inb`, `cli`/`sti`/`hlt`.
- **The kernel assembler** adds memory operands, 8/16-bit registers, `push`/`pop`, `call`, `in`/`out`, `setCC`,
  `movzx`/`movsx`, `idiv`, `lidt`/`lgdt`, `iretq`, `int` and `syscall`, and picks short jumps where they reach. Whole
  programs come out byte for byte the same as GNU `as` + `ld`.
- **Kernel-sized programs**: `struct` with `impl` methods (by reference, `self`), nested structs, `enum` values,
  `match` on numbers, ranges, strings and enum values, `print` and `"{x}"` strings with no heap, constant tables
  (`list<u8>`, `list<string>`), `for x in TABLE`, default and named arguments, inferred return types, `bool`,
  `??`, `addr(x)`, calls through variables and `import "file.rbis"`. Only functions that are used get compiled.
- **Interrupts**: one `@interrupt` function receives every interrupt and exception with an `InterruptFrame`; rbis
  writes the 256 entry stubs, and `interrupts_init()` loads the table. Also `lidt`, `lgdt`, `invlpg`, control
  registers, `rdmsr`/`wrmsr`, `cpuid`, Limine's memory map (`memmap_count`, `memmap_entry`) and `hhdm_offset()`.
- **The RBI Kernel** ([RBI-OS-](https://github.com/Edx-X11/RBI-OS-)), RBI OS's kernel written in RBIScript: E_DX Rose
  console, PIC, 100 Hz timer, UK/US PS/2 keyboard, page allocator and the `rbi>` shell, tested in QEMU by typing
  into it.
- **Tests**: 61 feature checks, a kernel-language test, 16 programs that must be refused with clear messages, GNU
  `as` comparisons of whole programs, and QEMU boots of the example kernel on BIOS, UEFI, a signed image and a
  tampered one (refused), plus an interrupt kernel that catches a breakpoint and a page fault. Wiki kernels
  (`rbis-bare` blocks) must build.
- New guide: [Bare Metal and Kernels](https://script.etworks.xyz/bare-metal.html). Example: `examples/os/hello-kernel.rbis`.

## 0.12

- **`asm!`**: x86-64 assembly (Intel syntax) inside `unsafe`, run for real on Linux. rbis has its own assembler,
  checked byte for byte against GNU `as`: arithmetic, logic, shifts, `imul`, `popcnt`/`lzcnt`/`tzcnt`, `bswap`,
  `cmovCC`, jumps to labels, `cpuid`, `rdtsc`. Arguments in `rdi`..`r9`, the answer in `rax`. No memory operands, no
  stack access (callee-saved registers are saved for you), no division and no system calls, so code can't hurt the
  program around it; privileged instructions are refused with an explanation. `asm.fn` compiles once,
  `asm.bytes`/`asm.hex` show the machine code anywhere. New error: `AsmError`.
- **eBPF kernel hooks**: `@kernel_hook("tracepoint:...", fields:, comm:, pid:, filter:)` and
  `@kernel_count(..., by:, every:)` functions run when things happen in the Linux kernel, through one bpftrace
  program (with sudo when needed). `kernel.script()`, `kernel.hooks()`, `kernel.stop()`; `--dry-run` shows the
  program. CI runs real hooks as root.
- **`rbis new NAME -t tool|service|app|setup`**: a project with a working script, tests and a README.
- **`rbis watch FILE`**: run again on every save. **`rbis explain WORD`**: what an error, keyword or module is and
  what to do. **`rbis doctor`**: checks the setup.
- **The prompt**: `:doc NAME` and `:time CODE`.
- A lambda written inside `unsafe { }` is unsafe too (like Rust closures). `list.decode()` turns bytes into text.
- New example: `examples/cpu-info.rbis` (the CPU's maker and features with `cpuid`, its cycle rate with `rdtsc`).

## 0.11

- **Documentation, much more of it.** New wiki pages (and site pages): a 13-chapter **Tutorial** that builds a
  complete tool, a **Cookbook** of 30+ recipes, **Coming from other languages** (Python, Bash, C#, Java,
  JavaScript), a **CLI reference** and **FAQ and troubleshooting**; Getting Started rewritten (every install route,
  the prompt, editor setups for VS Code, Neovim, Helix and Emacs, updating, building from source).
- **The site**: search across every page and example (press `/`), a docs hub, an examples gallery generated from
  `examples/`, grouped navigation, previous/next links and "suggest a change" links.
- **Every code block in the wiki is checked** with `rbis check` in CI (`tests/docs/check_docs.py`).
- **`assert` is a statement**: `assert total == 3` or `assert ok, "why"`; a failure shows the code and both sides of a
  comparison. `assert(...)` still works.
- **Data size units**: `kb mb gb tb` (1000s) and `kib mib gib tib` (1024s) convert like time units:
  `12.5.gb + 400.mb`, `1.gib.to(:mib)`. `.to(:unit)` takes a symbol as well as a string.
- **`x => {name: x}` returns a table** (in lambdas and `match` arms), instead of being read as a block.

## 0.10

- **C functions**: `extern "c" fn strlen(s: string): u64`, called inside `unsafe`. Any library (`"m"`,
  `"sqlite3"`, a path); integers, floats, bool, strings and pointers cross over. Works on Java 21 and newer.
- **Real memory**: `mem.alloc`, `*p`, `p[i]`, `p + n`, `p as *mut u8`, `mem.cstring`/`string`/`bytes`/`view`/`free`.
  Every read and write is checked against memory rbis knows, so an overrun, a use after free or a hardware address
  is a `MemoryError`, never a crash.
- **Layouts**: `layout Header packed { magic: u32, flags: u8 { ready: 1, mode: 3 }, name: char[16] }` with C
  alignment, bit fields and `char[n]` strings; `.new()`, `.at(ptr)`, `.size`, `.offset_of()`, `.fields()`.
- Native code is off under `--sandbox`, `with caps` and apps unless allowed (`--allow-native`, `caps(native: true)`).
  New errors: `UnsafeError`, `MemoryError`, `NativeError`. A pointer outside a known block is now a `MemoryError`.
- Launchers pass `--enable-native-access=ALL-UNNAMED`; the jar's manifest says the same for Java 22+.
- Fixed: a hex number in a literal type (`*(0xb8000 as *mut u16)`) crashed the parser.
- New example: `examples/native.rbis` (`uname()` into a `struct utsname`).

## 0.9

- **`with env(packages: [...], vars:, path:, dir:, pure:)`** (from Nix): programs a block needs are found, or
  installed with the package manager after asking; variables, PATH and folder are set for the block and put back.
  `pure: true` lets only the listed programs run. Packages can be named per manager. `EnvError`s say what to install.
- **Capability values**: `cap.read(path)`, `cap.write(path)`, `cap.run("git")`, `cap.net("host")` hand one right to
  code as a value, which works even inside `with caps()`. `narrow` and `read_only` make smaller ones; you can't make
  one for what you can't do; `cap<Read, "/var/health">` types ask for one.
- **Platforms and apps** (from Roc): `platform Notes(read: [...]) { fn ... }` and `app "todo" uses Notes { }`. An app
  has no access of its own and none of the script's names; platform functions run with the platform's limits.
  New example: `examples/platform-app.rbis`.
- That finishes the ideas list, apart from the parts that need a native target.

## 0.8

- **Capabilities**: `rbis --sandbox file.rbis` runs a script with no file, command, network or environment access,
  and `--allow-read=`, `--allow-write=`, `--allow-run=`, `--allow-net=` and `--allow-env=` give back exactly what
  it needs. `with caps(read: [...], run: [...]) { }` does the same for one block. Limits only narrow, and tasks,
  timers, event handlers and functions made inside keep them. A limited `run` takes only plain commands from the
  list (no `;`, `|`, `&&` or redirects slipping a second program in). `CapabilityError`s say what was refused and
  what is allowed; `sys.caps` has `can`, `limited` and `describe`. CI checks the command-line sandbox.
- Every file operation rbis does for a script now goes through one checked place (`Disk`).

## 0.7

- **Dialects** (from Rebol): `#[ ... ]` blocks of words that mean nothing yet, and `dialect Name { phrases }` to
  give them a meaning: `allow (ports: Int...) from? (zone: Word)? => ...`. Lines are read one at a time, phrases
  can be optional (`?`) and take several values (`...`), `on start`/`on end` and `run(block)` for nested blocks.
  A line that fits nothing is a `DialectError` naming the closest phrase. `Name #[ ... ]` calls with a block.
- **`net.rules #[ allow 22 from lan  deny all ]`**: an nftables file and ufw commands from a few words (it
  changes nothing itself). CI checks the output with `nft -c`. Written in RBIScript, as a dialect.
- **`ui.render #[ title "..."  button "OK" { } ]`** and `ui.build`: view pieces from a few words.
- New types for `fn` parameters and slots: `Word`, `Block` and `Code`. New example: `examples/firewall.rbis`.

## 0.6

- **Queries**: `select p.name from p in people where p.age >= 18 order by p.age desc limit 3`, with
  `group by key into g` (`g.key`, `g.items`, `g.count`), `having`, several `order by` keys (`asc`/`desc`, ties keep
  their order, `nil` last, column names allowed), `offset` and `select distinct`. One column gives plain values,
  several (or a named one) give tables. The clause words are only keywords inside a query.
- **`pre(x)`** (from Lucid): the value a variable had before its latest change, or `pre(x, otherwise)`.
- **Rules** (from Inform 7): `rule "low health" when player.hp < 20 { }` runs each time its condition turns true,
  looked at again only when something it reads changes. The `rules` module lists them, switches them off and on and
  counts how often they ran. New example: `examples/package-report.rbis`.
- The language server, VS Code grammar, site highlighter and EBNF know the new syntax; rules show in the outline.

## 0.5

- **The `ai` module** (off until you turn it on): `ai.ask`, `ai.chat`, `ai.extract(text, as: Struct)` and
  `@tool("...")` functions the model may call. Claude through Anthropic's API (Bearer key, `anthropic-version:
  2026-10-21`), OpenAI and any OpenAI-compatible server, Ollama for models on your own computer, and `ai.mock` for
  tests. `AIError`s say what to fix. CI checks both request formats and a tool round trip against a fake server.
- **`@persist` values**: a `var` keeps its value between runs, saved when it changes and when the script ends;
  `@persist(file: ...)` to share one file between scripts. `sys.state`: `path`, `save`, `forget`, `clear`,
  `snapshot` and `restore`.
- **Grains** (from Orleans): `grain Wallet { }`, then `Wallet.get("maddie")`: one per id, one call at a time (a
  second caller waits, even while the first call sleeps), and with `@persist` their fields are kept between runs.
  `Wallet.ids()`, `Wallet.forget(id)`.

## 0.4

- **Services**: a `service Name(start:, restart:, after:) { }` block becomes a real service with
  `rbis service install`: a systemd unit (plus a `.timer` for `every()`/`at()`, or a udev rule that starts it when a
  USB device is plugged in) on Linux, a scheduled task on Windows, a LaunchAgent on macOS. `rbis service` also
  shows, lists, removes, starts, stops and reads the logs of them; steps that need an administrator are printed, not
  run. `rbis --service Name file.rbis` runs one block; `sys.services.render()` shows the files.
- **Fuzzing**: `fuzz "name" (text: String, n: Int) { }` runs with many made-up values (100 per `rbis test`, more
  with `--fuzz N`), leaning on edge cases, and shrinks a failure to the smallest input that still fails.
- **Views in windows**: `view.show()` opens an E_DX Rose window (buttons and toggles work, it redraws as state
  changes); `view.snapshot("view.png")` draws a picture with no screen needed; `view.layout()` for tests. Toggles
  take a `{ |on| ... }` block. New example: `examples/counter-window.rbis`.
- **Time**: `1.hour`, `30.minutes`, `2.seconds`, `1.week` and friends.

### Changes and fixes (the first fuzz run found the first two)

- **Ranges count up**: `1..<0` used to count down and give `[1]`, so `for i in 1..<len(xs)` broke on empty lists
  (and `for i in 1..n` ran twice when `n` was 0). Ranges whose end comes first are now empty; count down with
  `(1..5).reversed()`, `5.down_to(1)` or `.step(-1)`. `range(5, 0)` is empty, like Python.
- **Numbers compare like maths**: `0.0 <= -0.0` was false and `NaN == NaN` was true.
- Windows services run as you (the task names your account), so installing one needs no administrator.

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
