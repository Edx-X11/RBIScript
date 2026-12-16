# RBIScript for VS Code

Support for [RBIScript](https://script.etworks.xyz/) (`.rbis`), the RBIndustries scripting language:

- **Errors as you type**: RBIScript's own messages and hints, from the real parser
- **Completion**: keywords, built-ins, modules and their members (`fs.`, `sys.pkg.`), enum variants, class members, your own functions and variables, and system events after `:`
- **Hover**: signatures, with the `//` comments above a declaration; what a module or keyword does
- **Go to definition** and the **Outline** view
- **Syntax highlighting**: strings with `{expr}` pieces, `$ command` lines, `` `backticks` ``, units like `72<bpm>`, symbols, decorators, and the rest of the language
- **Snippets**: `fn`, `struct`, `enum`, `match`, `try`, `behavior`, `view`, `test`, `pkg` and more
- **Commands**: *RBIScript: Run this file* (also the ▶ button), *Check this file*, *Run tests in this folder* and *Open the REPL*

It runs the `rbis` command (errors, completion and the rest come from `rbis lsp`, in rbis 0.3 and newer), so [install RBIScript](https://script.etworks.xyz/getting-started.html) first. If `rbis` isn't on your PATH, set `rbiscript.command` to its full path. To turn the language server off, set `rbiscript.languageServer` to false; *RBIScript: Restart the language server* restarts it.

Colours come from your theme; [E_DX Rose](https://github.com/Edx-X11/E_DX-Rose) is the matching one.

MIT licence · [source](https://github.com/Edx-X11/RBIScript/tree/main/editors/vscode)
