# Grammar and internals

## The grammar

The full grammar is in [`docs/rbiscript.ebnf`](https://github.com/Edx-X11/RBIScript/blob/main/docs/rbiscript.ebnf).
It started from E_DX's draft and describes what the parser reads today. A few rules that make the syntax work:

- **`$` means three things.** `$"..."` is a string, `$NAME` reads an environment variable, and `$ ` (a dollar and a
  space) at the start of a statement is a shell line that runs to the end of the line.
- **`or` means two things.** `a or b` is the usual "either"; `a or { ... }` is a fallback block, handled at the
  same level so both read naturally.
- **Units vs comparisons.** `72<bpm>` with no spaces is a number with a unit; `72 < bpm` is a comparison.
- **Symbols vs colons.** `:name` is a symbol only after a space, a bracket or an operator, so `x: Int` and
  `hp: 100` stay ordinary colons.
- **Two type styles.** `Type name` (C#/Java) and `name: Type` (Rust/TypeScript) both work in variables, parameters
  and fields. The parser reads ahead: if it sees a type followed by a name, it's the first style.
- **Braces after a call.** `Button("Go") { ... }` passes a block. In `if`, `while`, `for` and `match` headers a `{`
  always starts the body instead.
- **Newlines.** A newline ends a statement, except inside `( )` and `[ ]`, after an operator or comma, and before a
  line that starts with `.`, `?.` or `|>`.

## How rbis works

`rbis` is a single Java 21 program with no dependencies.

| Part | Where | What it does |
| --- | --- | --- |
| Lexer | `lang/Lexer.java` | Text to tokens, including the `$` and unit rules above |
| Parser | `lang/Parser.java` | Tokens to a syntax tree (`lang/Node.java`): precedence climbing for expressions |
| Interpreter | `runtime/Interpreter.java` | Walks the tree: scopes, calls, classes, match, concurrency |
| Types | `runtime/Types.java` | Gradual type checks, casts, class/enum/interface declarations |
| Values | `runtime/*.java` | Tables, enums, ranges, units, paths, channels, coroutines, errors |
| Shell | `runtime/Shell.java`, `Expecter.java` | Running commands, quoting values, expect |
| Library | `lib/*.java` | sys, sh, pkg, hw, fs, json, http, time, math, term, rose, crate, weather, baafetch |
| Tools | `Main.java`, `Repl.java`, `TestRunner.java` | The `rbis` command, the prompt, `rbis test` |

Syntax tree nodes are Java records in a sealed interface, and the interpreter switches over them with pattern
matching. Control flow (`return`, `break`, `continue`) travels as lightweight exceptions without stack traces.

**Concurrency.** `spawn`, coroutines and `after` timers run on Java virtual threads. One lock (like Python's GIL)
means only one runs RBIScript code at a time, so nothing sees half-changed data; anything that waits releases the
lock so the others carry on.

**Errors.** Each error records the line and column of the innermost expression that failed, and the chain of calls
it came through, so the report can underline the exact spot.

## Building it yourself

```sh
git clone https://github.com/Edx-X11/RBIScript
cd RBIScript
mvn -B verify          # builds target/rbis.jar and runs rbis test on tests/
java -jar target/rbis.jar examples/tour.rbis
```

Without Maven: `javac --release 21 -d out $(find src/main/java -name '*.java')` then
`java -cp out xyz.etworks.rbiscript.Main`.
