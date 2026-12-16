# FAQ and troubleshooting

## About RBIScript

**What is RBIScript for?**
Scripts you'd otherwise write in Bash or Python: installers and post-install setups, system tools, backups,
automation, small desktop helpers, background services. It's at its best where a script runs commands and has to
cope when they fail. It was made by Maddie/Matta (E_DX) for RBIndustries, and grew into a general language.

**Is it fast?**
It's an interpreter running on Java, so it starts in a fraction of a second and is quick enough for scripts, which
spend most of their time waiting on commands, disks and the network. It's not meant for number-crunching in tight
loops; call a C library with `extern` or a program with `$` for that.

**Why Java?**
One `rbis.jar` runs the same on Linux, Windows and macOS with no compiling, and Java's standard library covers
files, networking, windows and even native code. You need Java 21 or newer installed; that's the one dependency.

**Is it free?**
Yes, MIT licensed. Use it for anything, including work.

**Can I use it on Windows and macOS?**
Yes. Shell commands go through `sh` on Linux and macOS and `cmd` on Windows; `pkg.install` knows winget and Homebrew;
services become scheduled tasks or LaunchAgents. A few things are Linux-only and say so (udev rules, `/sys` files).

**Does it need the internet?**
No. Nothing is sent anywhere unless a script asks: `http`, `weather` and the `ai` module (which is off until a script
turns it on) are the only things that go online.

## Writing scripts

**Why did my script stop at a `$` line?**
The command failed (exited with a non-zero code), and a failed `$` line stops the script so a broken step can't be
skipped silently. The error says which command and its exit code. To carry on anyway: `$ cmd or { print("skipped") }`.
To look at the result yourself, use backticks: `` let r = `cmd`; if !r.ok { ... } ``.

**`let` or `var`?**
`let` for values that never change (most of them), `var` for ones that do. Changing a `let` is an error that
points at the line, which catches a surprising number of mistakes.

**Do I have to write types?**
No. Leave them out and RBIScript works them out; write them (`let port: Int = 8080` or `int port = 8080`) where
they make the code clearer or you want rbis to hold you to them.

**How do I read a file next to my script?**
Paths are relative to where you run rbis from. `sys.script()` is the script's own path, so
`sys.script().parent / "data.json"` is next to it, wherever you run it from.

**How do I pass a value with spaces to a command?**
Just put it in `{...}`: `` `ffmpeg -i {input} {output}` `` quotes both, spaces, quotes and all.

**How do I run something as root?**
`$ sudo pacman -S foo` works like in a terminal (sudo asks for your password). `sys.is_root()` says whether the
script is already root. Don't run whole scripts with sudo unless they need it.

**How do I stop a running script?**
Ctrl+C. Long-running scripts (with timers, `fs.watch`, events or services) keep going until you do, or until they
call `sys.exit()`.

**Where do `print`s from a service go?**
To the service's log: `rbis service logs NAME` (on Linux this is `journalctl --user -u rbis-name`).

## Errors

**What does this error mean?**
`rbis explain ShellError` (or any error type) says what it means and what to do; it works for keywords and modules
too (`rbis explain match`, `rbis explain fs`). `rbis doctor` checks your setup.

**What do the error types mean?**

| Error | Usually means |
| --- | --- |
| `SyntaxError` | The code can't be read: a missing `}`, a stray character. The caret points at it |
| `NameError` | A name that doesn't exist (often a typo; the hint suggests the closest match) |
| `TypeError` | A value of the wrong kind: adding a string to a number, calling something that isn't a function |
| `ValueError` | The right kind but a bad value: `"12a".to_int()`, a port of 70000 |
| `IOError`, `FileNotFound` | A file or folder problem |
| `ShellError` | A `$` command failed |
| `HttpError` | The network failed, or a non-2xx reply with `check: true` |
| `CapabilityError` | Something a sandbox or `with caps(...)` doesn't allow |
| `MemoryError`, `UnsafeError`, `NativeError` | Native code: memory rbis doesn't know, a pointer outside `unsafe`, a missing C function |
| `AssertError` | A test's `assert` failed |
| `AsmError` | `asm!` code the assembler can't or won't take (the message says which line and why) |

Every error is an `Error`, and they nest (`FileNotFound` is an `IOError`), so `catch (IOError e)` catches all file
problems. [[Errors and Testing]] has the full family.

**The error points at the wrong line.**
It points at where rbis noticed. For a missing `}`, that's often the end of the file; look above for the block that
was never closed. `rbis check` finds these without running anything.

**`Unexpected '{' ...` after `=>`.**
`x => { ... }` is a block of statements. To return a table from a one-line lambda, write the table directly:
`x => {name: x}` works; `x => { {name: x} }` doesn't.

## Installing and running

**`rbis: command not found`.**
The install folder isn't on your PATH yet. Open a new terminal, or add `export PATH="$HOME/.rbis/bin:$PATH"` to
`~/.bashrc` or `~/.zshrc` (fish: `fish_add_path ~/.rbis/bin`). On Windows, sign out and in again after installing.

**`rbis needs Java 21 or newer`.**
Install Java ([[Getting Started]]), or set `JAVA_HOME` to the Java you want the launcher to use.

**Odd characters (`Â·`, `â”€`) on Windows.**
Use the `rbis` launcher (it switches the console to UTF-8) or Windows Terminal. Old consoles running
`java -jar rbis.jar` directly get plain replacements instead.

**Colours appear in a log file, or don't appear in a terminal.**
Colour turns off by itself when output isn't a terminal. `NO_COLOR=1` or `--no-color` forces it off; `RBIS_COLOR=1`
forces it on.

**`WARNING: A restricted method in java.lang.foreign.Linker has been called`.**
Java prints this the first time a script uses native code (`extern`), when it's started without the launcher. The
`rbis` launchers pass `--enable-native-access=ALL-UNNAMED`, which silences it; add the same flag if you run
`java -jar rbis.jar` yourself.

**A package won't install.**
`pkg.install` uses your system's package manager, so the error is that manager's. `rbis --dry-run` shows the exact
command; try it in a terminal. On Arch, AUR packages need an AUR helper (`paru` or `yay`) and `aur: true`.

**The window (`view.show()`) doesn't open.**
It needs a desktop session. Over SSH or in a container, use `view.snapshot("view.png")` to draw a picture instead,
or `render(view)` for text.

## The editor

**The VS Code extension doesn't show errors.**
It runs `rbis lsp`, so `rbis` must be on the PATH that VS Code sees (start VS Code from a terminal after installing,
or set `rbiscript.command` to the full path). *RBIScript: Restart language server* from the command palette picks up
changes.

**Can I use another editor?**
Yes: anything that speaks the Language Server Protocol can run `rbis lsp`. [[Getting Started]] has setups for Neovim,
Helix and Emacs.

## Getting help

- Search this wiki (the [website](https://script.etworks.xyz/) has a search box at the top of every page).
- [Open an issue](https://github.com/Edx-X11/RBIScript/issues) with the script, what you expected and what happened.
  `rbis version` output helps.
