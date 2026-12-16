# Getting started

## 1. Install Java 21

RBIScript runs on Java 21 or newer.

| System | Command |
| --- | --- |
| Arch / CachyOS | `sudo pacman -S jre21-openjdk` |
| Windows | `winget install EclipseAdoptium.Temurin.21.JDK` |
| macOS | `brew install --cask temurin@21` |
| Others | [adoptium.net](https://adoptium.net/) |

## 2. Install rbis

**Linux and macOS**

```sh
curl -fsSL https://script.etworks.xyz/install.sh | sh
```

**Windows (PowerShell)**

```powershell
irm https://script.etworks.xyz/install.ps1 | iex
```

Both installers download the newest release, check every file against its SHA-256 and put `rbis` in your user
folder (`~/.rbis/bin` or `%LOCALAPPDATA%\RBIScript\bin`). The Windows one adds it to your PATH and adds
*Run with RBIScript* to the right-click menu of `.rbis` files. Run either one again to update.

**Arch:** `yay -S rbiscript-bin` (or `paru -S rbiscript-bin`) installs it from the AUR, with updates.

You can also download `rbis.jar` from [Releases](https://github.com/Edx-X11/RBIScript/releases) and run
`java -jar rbis.jar`.

**On Windows**, the `rbis` launcher switches the console to UTF-8 while it runs, so ticks, arrows and box lines
show properly in Command Prompt, PowerShell, Windows Terminal and Git Bash. Running `java -jar rbis.jar` directly
in an older console still works: characters the console can't show are swapped for plain ones (`›` becomes `>`)
instead of turning into `Â·`. Colour is on in Windows Terminal, VS Code and Git Bash; set `RBIS_COLOR=1` to force
it on anywhere, or `NO_COLOR=1` to turn it off.

## 3. Say hello

Make `hello.rbis`:

```rbis
#!/usr/bin/env rbis
import rbi.rose

let name = sys.args.first() ?? "world"
print(rose.pink($"Hello, {name}!"))
```

Then run it:

```sh
rbis hello.rbis Maddie
```

On Linux and macOS you can also `chmod +x hello.rbis` and run `./hello.rbis`.

## 4. Try the prompt

Run `rbis` with nothing after it to open the interactive prompt. Type code and press Enter; unfinished blocks carry
on to the next line.

```text
rbis› [x * x for x in 1..5]
[1, 4, 9, 16, 25]
rbis› `uname -r`.out
"6.12.4-arch1-1"
rbis› :quit
```

`:help` lists the prompt's commands (`:vars`, `:load`, `:reset`, `:clear`, `:quit`).

## 5. Commands

| Command | What it does |
| --- | --- |
| `rbis FILE.rbis [ARGS]` | Run a script (`ARGS` are in `sys.args`) |
| `rbis` | Open the interactive prompt |
| `rbis -e "CODE"` | Run one line |
| `rbis - [ARGS]` | Run a script read from standard input (`curl ... \| rbis -`) |
| `rbis check FILE...` | Find syntax mistakes without running anything |
| `rbis test [PATH...]` | Run tests (see [[Errors and Testing]]) |
| `rbis --dry-run FILE` | Print `$` commands and package installs instead of running them |
| `rbis --no-color ...` | Plain output (also `NO_COLOR=1`) |
| `rbis version` / `rbis help` | Version and help |

## 6. Editor support

The VS Code extension shows RBIScript's own errors as you type, completes names (including module members after
`fs.` and enum variants after `Mood.`), shows signatures and `//` comments on hover, jumps to definitions and fills
the Outline view. It also adds highlighting, snippets and a ▶ button. Search for **RBIScript** in the Extensions view,
or download `rbiscript-*.vsix` from [Releases](https://github.com/Edx-X11/RBIScript/releases) and choose
**Install from VSIX...** under `···`.

Other editors can use the same language server: it's `rbis lsp`, speaking the Language Server Protocol over
stdin and stdout. In Neovim:

```lua
vim.filetype.add({ extension = { rbis = 'rbiscript' } })
vim.lsp.start({ name = 'rbis', cmd = { 'rbis', 'lsp' }, filetypes = { 'rbiscript' } })
```

Next: the [[Language Guide]].
