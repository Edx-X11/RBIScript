# RBIScript design notes

RBIScript (`.rbis`) is the RBIndustries scripting language: readable like Python, structured like C# and Java, and
shell-first so it can replace bash for RBI OS installers and tools. The interpreter is written in Java 21, next to
`rbi.jar` and `rbicrate-core`.

## Goals

1. **Readable**: Python's ease (`for x in list`, comprehensions, `and`/`or`/`not`, slicing).
2. **Structured**: braces, classes, interfaces, `try/catch/finally`, optional static types.
3. **Shell-first**: running a command is as short as in bash, with real error handling.
4. **RBI-native**: `.rbicrate`, EDX Live Weather, baafetch and E_DX Rose built in.
5. **No surprises**: semicolons optional, a newline ends a statement, and errors point at the exact spot with a hint.

## Decisions (December 2026)

| Question | Decision |
| --- | --- |
| Function keyword | `fn` |
| Where types go | Both: `int x` / `list<string> pkgs` (C#/Java) and `x: Int` (Rust/TypeScript), in variables, parameters and fields |
| Constructors | `init(...)` |
| A failed `$ cmd` | Stops the script with a `ShellError`, unless caught with `try` or `or { }` |
| File extension | `.rbis` |
| `let` / `var` | `let` can't change, `var` (and `Type name`) can |
| `..` | Includes the end (`0..10`); `..<` leaves it out |
| `/` on two Ints | A whole number (C#/Java); use a Float for fractions |
| Truthiness | Python's: `0`, `""`, `[]`, `null`, `false`, failed commands and errors are false |

## Where the ideas come from

| From | What |
| --- | --- |
| Python | comprehensions, slices, `and`/`or`/`not`, `in`, truthiness, `%` formatting |
| C# / Java | braces, `class`, `interface`, `{ get; set; }`, `?.`, `??`, LINQ names, `new`, `try/catch/finally`, `using`, `int x` |
| Rust | `let`/`var`, `fn`, `struct` + `impl`, enums with data, `match`, `T!E` and `?`, `x: Int` |
| TypeScript | union and literal types, `type` aliases, interfaces that match by shape |
| Ruby | symbols, postfix `if`/`unless`, `5.times { \|i\| }` blocks |
| Lua | tables that are list and map at once, coroutines |
| Go | `spawn`, channels and `<-`, `defer` |
| Swift | `view`/`body`, `@state`, units of measure, `p"paths"` |
| Udon (VRChat) | ideas only: `behavior`, `on` events, events by name, `@synced` + `sync()`, ownership, `on_change`, `after 5.sec =>` |
| Papyrus | `script` blocks, `register_timer`, `register_event`, `@prop` |
| Erlang | `supervisor` blocks |
| Janet | `peg { }` grammars |
| Nushell / PowerShell | command results with `.out`/`.err`/`.code`, processes as objects |
| Elm / Gleam | friendly error reports |
| Zig / C | `unsafe`, raw pointers, `asm!`, sized integers (checked, but need a native target to run) |
| Ada | range types: `Int in 25..240` |
| COBOL / SQL | exact decimals: `12.50d` |
| Tcl / Expect | `expect` blocks for interactive installers |
| WitcherScript / REDscript | class `state`s, `@wrap` |
| F# / Elixir | `\|>` pipelines |
| Scala | `_` placeholder lambdas |

The full grammar is in [`rbiscript.ebnf`](rbiscript.ebnf). Ideas not built yet are on the
[roadmap](../wiki/Roadmap-and-Contributing.md).
