# CLI reference

Everything the `rbis` command does. `rbis help` prints a short version.

```text
rbis [OPTIONS] FILE.rbis [ARGS...]
rbis [OPTIONS] COMMAND [...]
```

Options go before the file or command; everything after the file name is the script's own arguments (`sys.args`).

## Commands

| Command | What it does |
| --- | --- |
| `rbis` | Open the interactive prompt (also `rbis repl`) |
| `rbis FILE.rbis [ARGS...]` | Run a script. `ARGS` arrive in `sys.args`; if the file has `fn main(args)`, it's called with them |
| `rbis -e "CODE"` | Run one line of code |
| `rbis - [ARGS...]` | Run a script read from standard input: `cat setup.rbis \| rbis -` |
| `rbis new NAME [-t KIND]` | Start a project in a new folder: `tool` (the default), `service`, `app` or `setup`, each with a working script, tests and a README |
| `rbis watch FILE [ARGS...]` | Run a script, then run it again every time a `.rbis` file next to it is saved |
| `rbis explain WORD` | What an error (`rbis explain ShellError`), keyword (`match`) or module (`fs`) is, and what to do about it |
| `rbis doctor` | Check the setup: Java, rbis on PATH, the package manager, the editor, `asm!`, kernel hooks, the `@persist` store |
| `rbis build FILE [OPTIONS]` | Compile a bare-metal program (a kernel) to machine code, with no operating system underneath (see below) |
| `rbis check FILE...` | Read files and report mistakes without running anything (exit code 1 if any) |
| `rbis fmt [PATH...]` | Lay out files the one RBIScript way (see below); with no path, every `.rbis` under the current folder. `--check` changes nothing and exits 1 if anything would change; `--diff` shows what would |
| `rbis test [PATH...]` | Run tests (see below); with no path, everything under the current folder |
| `rbis service ...` | Turn `service` blocks into real services (see below) |
| `rbis lsp` | The language server, for editors (it talks over standard input and output) |
| `rbis ast FILE` | Show how a file is read, as a tree (for debugging the language itself) |
| `rbis version` | Version, Java version and system (also `--version`, `-v`) |
| `rbis help` | Short help (also `--help`, `-h`) |


## rbis fmt

`rbis fmt` lays files out one way, so every RBIScript file reads the same. It only moves the space at the start and
end of lines and the blank lines between them; the code itself is never touched.

- Four spaces for each level of braces and brackets. A line that opens several at once (`foo({`) counts as one
  level, and a closing bracket lines up with the line that opened it.
- One more level for a line that carries on an expression from the line before (`|> sum()`, `.next()`, `+ x`), and
  for a query's `from`, `where`, `group by`, `order by` lines under its `select`.
- No spaces at the ends of lines, no tabs in indentation, no blank line just inside braces, at most one blank line in
  a row in a block and two at the top level, and one newline at the end. Windows line endings stay Windows line
  endings.
- Strings (triple-quoted ones too), `$` shell lines and `/* block comments */` keep their text exactly.

Before it writes anything, `rbis fmt` reads the result again and checks it has the same tokens, in the same order, as
the original: if not, the file is left alone and reported. A file with a mistake in it is reported and left alone too.

```sh
rbis fmt                    # every .rbis under this folder
rbis fmt src/main.rbis      # one file
rbis fmt --check            # in CI: exit 1 if anything isn't formatted
rbis fmt --diff kernel/     # see what would change
```

In VS Code (or any editor using `rbis lsp`), **Format Document** does the same.

## Options

| Option | What it does |
| --- | --- |
| `--no-color` | Plain output with no colours (also `--no-colour`) |
| `--color` | Colours even when the output isn't a terminal |
| `--dry-run` | Print `$` commands and package installs instead of running them. Backtick commands still run, because scripts read their output to decide what to do |
| `--sandbox` | No files, commands, network, environment variables or native code |
| `--allow-read[=PATHS]` | Reading these folders (comma-separated; `~` works). Without `=`, reading anything |
| `--allow-write[=PATHS]` | Writing in these folders |
| `--allow-run[=PROGRAMS]` | Running these programs, by name (`git,ffmpeg`), one plain command at a time |
| `--allow-net[=HOSTS]` | Connecting to these hosts (`api.github.com,*.etworks.xyz`) |
| `--allow-env[=NAMES]` | Reading these environment variables |
| `--allow-native` | C functions (`extern`) and raw memory, which can step around every other limit |
| `--service NAME` | Run only this `service` block of the file (what installed services do) |
| `--log FILE` | Send everything the script prints to this file (what services do on Windows and macOS) |

Any `--allow-...` turns the sandbox on for the kinds it doesn't name, so `rbis --allow-read=~/Music tag.rbis` can
read `~/Music` and nothing else. See [[Shell and System]] for what each kind covers.

## rbis test

```text
rbis test [PATH...] [--fuzz N] [--seed N] [--bench]
```

Finds `.rbis` files under each path (or the current folder) and runs:

- every `test "name" { }` block and `@test` function, reporting each with ✓ or ✗;
- every `fuzz "name" (x: Type) { }` block, 100 cases each (`--fuzz N` for more), shrinking a failure to the smallest
  input that still fails; `--seed N` repeats a run exactly;
- `bench "name" { }` blocks, only with `--bench`;
- files with a `name.out` next to them: the whole output must match;
- files with a `name.err` next to them: the script must fail, with an error of the type on the file's first line
  and every other line somewhere in the message.

The exit code is 0 when everything passed. [[Errors and Testing]] has the details.

## rbis service

```text
rbis service show FILE [--for linux|windows|macos] [--system]    the files install would write
rbis service install FILE [--system] [--dry-run]                 install and start a file's services
rbis service remove FILE|NAME [--system]                         stop and remove
rbis service list                                                services rbis installed
rbis service status NAME                                         running? (asks the service manager)
rbis service logs NAME [--follow]                                what it printed
rbis service start|stop|restart NAME
```

On Linux a service becomes a systemd user unit (with `--system`, a system unit), plus a `.timer` for
`every(...)`/`at(...)` or a udev rule for `usb(...)`. On Windows it's a Task Scheduler task; on macOS a LaunchAgent.
Steps that need an administrator are printed for you to run. [[Shell and System]] explains `service` blocks.

## rbis build

Compiles the bare-metal subset of RBIScript to x86-64 machine code. The guide is
[Bare Metal and Kernels](https://script.etworks.xyz/bare-metal.html).

| Option | What it does |
| --- | --- |
| `--target limine` | A 64-bit kernel ELF that the Limine bootloader starts, on UEFI or BIOS (the default) |
| `--target linux` | The same code as a tiny static Linux program, to try kernel code without rebooting |
| `-o OUT` | Where to write it (default: the file's name, with `.elf` for limine) |
| `--asm` | Also write the assembly next to it (`OUT.s`), which GNU `as` can read too |
| `--run` | Run it: linux programs directly, kernels in QEMU with the serial port in your terminal (needs `--iso`) |
| `--uefi` | With `--run`: boot under UEFI firmware (OVMF) instead of BIOS |
| `--iso` | Also make a bootable image, `OUT.iso`, with Limine, for UEFI and BIOS (needs `xorriso`) |
| `--limine DIR` | Where Limine's files are (default: `$LIMINE_DIR`, then `./limine-binary`, then `/usr/share/limine`) |
| `--sign KEY CERT` | Make the image ready for Secure Boot: pin the kernel and config by hash and sign Limine's EFI loader (needs `sbsign` and `mtools`) |

## Environment variables

| Variable | What it does |
| --- | --- |
| `NO_COLOR=1` | No colours |
| `RBIS_COLOR=1` | Colours even when output isn't a terminal |
| `RBIS_DRY_RUN=1` | The same as `--dry-run` |
| `RBIS_YES=1` | Answer yes to every `term.confirm` and install question (for unattended runs) |
| `RBIS_STATE_DIR` | Where `@persist` values are kept (default `~/.rbis/state`) |
| `RBIS_AI` | Which AI service the `ai` module uses: `anthropic`, `openai`, `ollama` or `off` |
| `RBIS_AI_MODEL`, `RBIS_AI_URL` | The model, and the server for OpenAI-compatible ones |
| `ANTHROPIC_API_KEY`, `OPENAI_API_KEY` | Keys for the `ai` module (it stays off until a script turns it on) |
| `RBIS_JAVA_OPTS` | Extra options for Java, passed by the `rbis` launcher (for example `-Xmx4g`) |
| `JAVA_HOME` | Which Java the launcher uses, when you have several |

## Exit codes

| Code | Meaning |
| --- | --- |
| 0 | The script finished (or every test passed, or every file checked) |
| 1 | The script stopped with an error, a test failed, or `rbis check` found a mistake |
| any | Whatever the script passed to `sys.exit(n)` |
| 2 | rbis itself was used wrongly (an unknown command or a missing file) |

## Files rbis uses

| Path | What's there |
| --- | --- |
| `~/.rbis/bin` (`%LOCALAPPDATA%\RBIScript\bin`) | `rbis` and `rbis.jar`, when installed with the installer |
| `~/.rbis/state` | `@persist` values and grains (or `RBIS_STATE_DIR`) |
| `~/.config/systemd/user/rbis-*.service` | Services installed by `rbis service install` (Linux) |
