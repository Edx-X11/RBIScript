# Getting started

This page takes you from nothing to running your own scripts, with your editor set up. It takes about ten minutes.
When you're done, the [[Tutorial]] builds a complete tool step by step.

- [1. Install Java](#1-install-java)
- [2. Install rbis](#2-install-rbis)
- [3. Check it works](#3-check-it-works)
- [4. Your first script](#4-your-first-script)
- [5. The prompt](#5-the-prompt)
- [6. Running scripts](#6-running-scripts)
- [7. Set up your editor](#7-set-up-your-editor)
- [8. Updating and removing](#8-updating-and-removing)
- [9. Building from source](#9-building-from-source)
- [If something goes wrong](#if-something-goes-wrong)
- [Where next](#where-next)

## 1. Install Java

RBIScript runs on Java 21 or newer (any distribution: Temurin, OpenJDK, Zulu...). Check what you have:

```sh
java -version
```

If that says 21 or higher, skip to step 2. Otherwise:

| System | Command |
| --- | --- |
| Arch, CachyOS, EndeavourOS, Manjaro | `sudo pacman -S jre21-openjdk` (or `jre-openjdk` for the newest) |
| Debian, Ubuntu, Mint, Pop!_OS | `sudo apt install openjdk-21-jre` |
| Fedora | `sudo dnf install java-21-openjdk` |
| openSUSE | `sudo zypper install java-21-openjdk` |
| Windows | `winget install EclipseAdoptium.Temurin.21.JDK` |
| macOS | `brew install --cask temurin@21` |
| Anything else | [adoptium.net](https://adoptium.net/) |

On Arch with several Javas installed, `archlinux-java status` lists them and `sudo archlinux-java set
java-21-openjdk` picks one.

## 2. Install rbis

Pick one way.

**Linux and macOS (the installer)**

```sh
curl -fsSL https://script.etworks.xyz/install.sh | sh
```

**Windows (PowerShell)**

```powershell
irm https://script.etworks.xyz/install.ps1 | iex
```

Both download the newest release, check every file against its SHA-256 checksum and put `rbis` in your own user
folder (`~/.rbis/bin`, or `%LOCALAPPDATA%\RBIScript\bin`), so they never need `sudo` or admin rights. The Windows
installer adds it to your PATH and adds *Run with RBIScript* to the right-click menu of `.rbis` files; on Linux and
macOS, if `~/.rbis/bin` isn't on your PATH yet, the installer prints the line to add to your shell's config.

> Piping a script into `sh` runs it, so you're trusting it. If you'd rather read it first:
> `curl -fsSL https://script.etworks.xyz/install.sh -o install.sh`, read it, then `sh install.sh`.

**Arch**

Every release has a `PKGBUILD` for `rbiscript-bin` attached. Put it in an empty folder and run:

```sh
makepkg -si
```

Once the package is published to the AUR, `yay -S rbiscript-bin` (or `paru`) does the same and keeps it updated.

**By hand, anywhere**

Download `rbis.jar` from [Releases](https://github.com/Edx-X11/RBIScript/releases) and run it with Java:

```sh
java -jar rbis.jar hello.rbis
```

The release also has the small `rbis` (Linux and macOS) and `rbis.cmd` (Windows) launchers: put one next to
`rbis.jar` in a folder on your PATH and you can type `rbis` instead. The launchers give scripts a bigger stack for
deep recursion, switch the Windows console to UTF-8, and pass the setting that native code (`extern`) needs.

## 3. Check it works

```sh
rbis version
rbis doctor
```

`rbis version` prints something like `rbis 0.12.1 (Java 21.0.5, Linux)`. `rbis doctor` checks the rest of your
setup (Java, PATH, your package manager, your editor) and says what, if anything, to fix. `rbis help` lists every
command, and the [[CLI Reference]] explains them all.

To start a project with everything in place (a script, tests and a README), use `rbis new`:

```sh
rbis new my-tool              # a command-line tool; also -t service, -t app or -t setup
cd my-tool
rbis main.rbis                # run it
rbis test                     # its tests
rbis watch main.rbis          # run it again every time you save
```

## 4. Your first script

Make a file called `hello.rbis` (any folder will do):

```rbis
#!/usr/bin/env rbis
import rbi.rose

let name = sys.args.first() ?? "world"
print(rose.pink("Hello, {name}!"))

let hour = time.hour()
let greeting = match hour {
    5..11 => "Good morning",
    12..17 => "Good afternoon",
    _ => "Good evening",
}
print("{greeting} from {sys.os}.")
```

Run it, with and without a name:

```sh
rbis hello.rbis
rbis hello.rbis Maddie
```

What's going on:

- `import rbi.rose` brings in E_DX Rose colours (`rose.pink`, `rose.green`, `rose.dim`...).
- `sys.args` holds what you typed after the file name; `.first()` is the first one, or `nil` if there isn't one,
  and `??` gives a fallback for `nil`.
- `{name}` inside a string puts the value there.
- `match` picks the first case that fits: `5..11` is a range, `_` matches anything.

## 5. The prompt

Run `rbis` with nothing after it to open the interactive prompt. Type code and press Enter to see the answer; a
block that isn't finished (an open `{`) carries on to the next line.

```text
rbis› 7 * 6
42
rbis› let sheep = ["Baa", "RedBaa", "BlueBaa"]
rbis› sheep.map(s => s.upper())
["BAA", "REDBAA", "BLUEBAA"]
rbis› [x * x for x in 1..5]
[1, 4, 9, 16, 25]
rbis› `uname -r`.out
"6.12.4-arch1-1"
rbis› fn twice(x) {
  ...   return x * 2
  ... }
rbis› twice(21)
42
rbis› :quit
```

| Prompt command | What it does |
| --- | --- |
| `:help` | List these commands |
| `:vars` | The names you've defined |
| `:load FILE` | Run a file here and keep its names, so you can try its functions |
| `:doc NAME` | What a function, keyword, module or error is |
| `:time CODE` | Run CODE and say how long it took |
| `:reset` | Forget everything you've defined |
| `:clear` | Clear the screen |
| `:quit` (or Ctrl+D) | Leave |

Errors in the prompt are shown and forgotten: you carry on where you were. `:doc NAME` says what a function,
keyword, module or error is, and `:time CODE` runs something and says how long it took.

## 6. Running scripts

| How | Example |
| --- | --- |
| A file | `rbis backup.rbis` |
| With arguments (in `sys.args`) | `rbis backup.rbis ~/Music --dry` |
| Directly (Linux, macOS) | `chmod +x backup.rbis`, then `./backup.rbis` (needs the `#!/usr/bin/env rbis` first line) |
| By double-click (Windows) | right-click a `.rbis` file → *Run with RBIScript* |
| One line | `rbis -e 'print(hw.gpu()?.name)'` |
| From standard input | `curl -fsSL https://example.com/setup.rbis \| rbis -` |
| Showing commands instead of running them | `rbis --dry-run setup.rbis` |
| With limits | `rbis --sandbox other.rbis`, `rbis --allow-read=~/Music tag.rbis` |
| Checking without running | `rbis check *.rbis` |
| Its tests | `rbis test` (every `test` block under this folder) |

If a file defines `fn main(args)`, rbis runs the top of the file and then calls `main` with the arguments, the way
C# and Java programs start. The exit code is 0 when a script finishes, 1 when it stops with an error, and whatever
you pass to `sys.exit(n)`.

## 7. Set up your editor

### VS Code (and VSCodium, Cursor)

The RBIScript extension highlights `.rbis` files and runs the language server, so you get:

- mistakes underlined as you type, with RBIScript's own messages and hints;
- completion of names, module members (after `fs.`) and enum variants (after `Mood.`);
- signatures and `//` doc comments on hover;
- go to definition (F12) and the Outline view;
- snippets, and a ▶ button that runs the file.

Download `rbiscript-*.vsix` from [Releases](https://github.com/Edx-X11/RBIScript/releases), open the Extensions
view and choose `···` → **Install from VSIX...** (once it's published to the Marketplace and Open VSX, searching
**RBIScript** there works too). The extension runs `rbis` from your PATH; set `rbiscript.command` in Settings to a
full path if it's somewhere else, and `rbiscript.languageServer` to `false` for highlighting only.

### Neovim

```lua
vim.filetype.add({ extension = { rbis = 'rbiscript' } })
vim.api.nvim_create_autocmd('FileType', {
  pattern = 'rbiscript',
  callback = function() vim.lsp.start({ name = 'rbis', cmd = { 'rbis', 'lsp' } }) end,
})
```

### Helix

In `~/.config/helix/languages.toml`:

```toml
[language-server.rbis]
command = "rbis"
args = ["lsp"]

[[language]]
name = "rbiscript"
scope = "source.rbis"
file-types = ["rbis"]
comment-token = "//"
language-servers = ["rbis"]
```

### Emacs (eglot)

```elisp
(define-derived-mode rbis-mode prog-mode "RBIScript")
(add-to-list 'auto-mode-alist '("\\.rbis\\'" . rbis-mode))
(with-eval-after-load 'eglot (add-to-list 'eglot-server-programs '(rbis-mode "rbis" "lsp")))
```

### Anything else

Any editor that speaks the Language Server Protocol can run `rbis lsp` (it talks over standard input and output).
Syntax highlighting for other editors can start from the TextMate grammar in
`editors/vscode/syntaxes/rbiscript.tmLanguage.json`.

## 8. Updating and removing

| Installed with | Update | Remove |
| --- | --- | --- |
| The installer | run the same install command again | delete `~/.rbis` (or `%LOCALAPPDATA%\RBIScript`) and its PATH line |
| The PKGBUILD or AUR | the new release's `PKGBUILD` with `makepkg -si` (or `yay -Syu`) | `sudo pacman -R rbiscript-bin` |
| By hand | download the new `rbis.jar` over the old one | delete the files |

Scripts keep working across updates: anything that changes how existing code behaves is called out in the
[changelog](https://github.com/Edx-X11/RBIScript/blob/main/CHANGELOG.md). rbis keeps `@persist` values in
`~/.rbis/state`; delete that too if you want a clean slate.

## 9. Building from source

You need Java 21 (the JDK, not just the runtime) and Maven:

```sh
git clone https://github.com/Edx-X11/RBIScript.git
cd RBIScript
mvn -q package               # builds target/rbis.jar and runs the language tests
java -jar target/rbis.jar test tests
```

[[Grammar and Internals]] explains how the interpreter is put together, and [[Roadmap and Contributing]] how to
send a change.

## If something goes wrong

**`rbis: command not found`.** The folder isn't on your PATH yet. Open a new terminal, or add
`export PATH="$HOME/.rbis/bin:$PATH"` to `~/.bashrc` / `~/.zshrc` (fish: `fish_add_path ~/.rbis/bin`).

**`rbis needs Java 21 or newer`.** Install Java (step 1), or point at a specific one with
`JAVA_HOME=/usr/lib/jvm/java-21-openjdk rbis ...`.

**Strange characters on Windows (`Â·`).** Use the `rbis` launcher, which switches the console to UTF-8, or Windows
Terminal. `java -jar rbis.jar` in an old console swaps characters it can't show for plain ones.

**No colours, or colours where you don't want them.** Colour turns off when output isn't a terminal. `RBIS_COLOR=1`
forces it on, `NO_COLOR=1` or `--no-color` turns it off.

More answers are in [[FAQ and Troubleshooting]].

## Where next

- [[Tutorial]]: build a complete tool, one idea at a time.
- [[Language Guide]]: everything the language can do.
- [[Cookbook]]: short, complete answers to common jobs.
- [[Coming from Other Languages]]: RBIScript next to Python, Bash and C#.
