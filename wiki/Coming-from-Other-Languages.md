# Coming from other languages

RBIScript borrows on purpose: Python's ease, C#'s and Java's structure, Bash's directness with commands. If you
already know one of those, this page is the quickest way in: the same idea, side by side.

- [From Python](#from-python)
- [From Bash](#from-bash)
- [From C# and Java](#from-c-and-java)
- [From JavaScript and TypeScript](#from-javascript-and-typescript)
- [Things that work differently](#things-that-work-differently)

## From Python

| Python | RBIScript |
| --- | --- |
| `name = "Rbi"` | `let name = "Rbi"` (can't change) or `var name = "Rbi"` |
| `count: int = 0` | `var count: Int = 0` or `int count = 0` |
| `f"Hi {name}"` | `"Hi {name}"` (every `"..."` string fills in `{...}`) |
| `None` | `nil` (also `null`; `None` works too) |
| `x if c else y` | `c ? x : y` |
| `def add(a, b=1): return a + b` | `fn add(a, b = 1) => a + b` |
| `lambda x: x * 2` | `x => x * 2` |
| `[x * x for x in xs if x > 0]` | `[x * x for x in xs if x > 0]` (the same) |
| `{k: v for k, v in d.items()}` | `{k: v for k, v in d}` |
| `range(10)` / `range(1, 11)` | `0..<10` / `1..10` (ranges include their end unless you write `..<`) |
| `for i, x in enumerate(xs):` | `for i, x in xs { }` |
| `len(xs)`, `xs.append(4)` | `xs.len()`, `xs.push(4)` |
| `sorted(xs, key=lambda p: p.age)` | `xs.sort_by(p => p.age)` |
| `d.get("k", 0)` | `d.get("k", 0)` or `d?.k ?? 0` |
| `try: ... except ValueError as e:` | `try { ... } catch (ValueError e) { }` |
| `raise ValueError("bad")` | `throw ValueError("bad")` |
| `with open(p) as f:` | `using (f = fs.open(p)) { }`, or just `fs.read(p)` |
| `import json` | `import json` (or just use `json`: built-in modules are always there) |
| `if __name__ == "__main__": main()` | `fn main(args) { }` is called for you |
| `@dataclass class P: x: int` | `struct P { x: Int }` |
| `match x: case 1: ...` | `match x { 1 => ..., _ => ... }` |
| `subprocess.run(["ls", "-l"])` | `` `ls -l` `` (captured) or `$ ls -l` (shown, stops on failure) |
| `async def` / `await` | `spawn { }` / `await task` (no colouring of functions) |

```rbis
// Python's "read a JSON file, filter, write another" in RBIScript
let users = json.parse("""[{"name": "Maddie", "active": true}, {"name": "Rue", "active": false}]""")
let active = [u.name for u in users if u.active]
print(active)
```

## From Bash

| Bash | RBIScript |
| --- | --- |
| `ls -l` | `$ ls -l` (stops the script if it fails, unlike Bash without `set -e`) |
| `out=$(uname -r)` | `` let out = `uname -r`.out `` |
| `if cmd; then` | `` if `cmd`.ok { } `` |
| `cmd \|\| echo failed` | `$ cmd or { print("failed") }` |
| `$?` | `` `cmd`.code `` |
| `"$HOME/x"` | `fs.home() / "x"` (paths join with `/`) |
| `$VAR`, `${VAR:-default}` | `$VAR`, `env.get("VAR") ?? "default"` |
| `export VAR=1` | `env.set("VAR", "1")` (seen by every command after it) |
| `for f in *.txt; do` | `for f in fs.glob("*.txt") { }` |
| `[ -f file ]`, `[ -d dir ]` | `fs.is_file(p"file")`, `fs.is_dir(p"dir")` |
| `command -v git` | `sh.has("git")` or `sh.which("git")` |
| `read -p "Name? " name` | `let name = term.input("Name? ")` |
| `sleep 5` | `sleep(5.sec)` |
| `trap cleanup EXIT` | `defer cleanup()` inside a function |
| `cmd &` and `wait` | `let t = spawn { $ cmd }` and `await t` |
| `crontab -e` | a `service` block with `start: every(1.hour)`, then `rbis service install` |
| quoting `"$file"` everywhere | not needed: `` `rm {file}` `` quotes values for you |

The big difference: **values go into commands safely.** In Bash, a filename with a space or a `;` in it can break or
hijack a command unless every use is quoted just right. In RBIScript, every `{value}` inside `` `...` `` or after `$`
is quoted automatically:

```rbis
let name = "My Game; echo sneaky"
let r = `ls -d {name}`        // runs: ls -d 'My Game; echo sneaky'  (one argument; echo never runs)
print(r.ok)
```

## From C# and Java

| C# / Java | RBIScript |
| --- | --- |
| `int count = 0;` | `int count = 0` (no semicolons needed) |
| `var list = new List<string>();` | `var list: List<String> = []` |
| `string? name = null;` | `var name: String? = nil` |
| `public int Hp { get; set; }` | `pub hp: Int { get; set; }` (a property; `{ get; }` is read-only) |
| `class Player : IDamageable` | `class Player implements Damageable` |
| `interface IDamageable { void Hit(int n); }` | `interface Damageable { fn hit(n: Int) }` |
| `enum Mood { Happy, Sleepy }` | `enum Mood { Happy, Sleepy, Baa(level: Int) }` (variants can carry data) |
| `switch (x) { case 1: ... }` | `match x { 1 => ..., _ => ... }` |
| `list.Where(x => x > 1).Select(x => x * 2)` | `list.where(x => x > 1).select(x => x * 2)` (LINQ names work) |
| `from p in people where p.Age > 18 select p.Name` | `select p.name from p in people where p.age > 18` |
| `try { } catch (IOException e) { } finally { }` | `try { } catch (IOError e) { } finally { }` |
| `using var f = File.OpenRead(p);` | `using (f = fs.open(p)) { }` |
| `async Task<int> F()` / `await F()` | `spawn { f() }` / `await task` |
| `public static void Main(string[] args)` | `fn main(args) { }` |
| `Console.WriteLine($"Hi {name}");` | `print("Hi {name}")` |
| `static extern int getpid();` (P/Invoke) | `extern "c" fn getpid(): i32` |
| `[StructLayout(Pack = 1)] struct H { }` | `layout H packed { }` |

Types are **gradual**: write them where they help and leave them out where they don't. Both styles mean the same:

```rbis
int lives = 3                 // C# style (a var)
var score: Int = 0            // TypeScript style
let name = "Rbi"              // worked out for you
lives -= 1
print(lives, score, name)
```

## From JavaScript and TypeScript

| JavaScript / TypeScript | RBIScript |
| --- | --- |
| `const x = 1; let y = 2;` | `let x = 1` (fixed) / `var y = 2` (changes) |
| `` `Hi ${name}` `` | `"Hi {name}"` |
| `x ?? y`, `a?.b` | the same |
| `(a, b) => a + b` | the same |
| `{name: "Rbi", hp: 3}` | the same (a table) |
| `arr.map(...).filter(...)` | the same |
| `===` | `==` (no loose equality to worry about) |
| `undefined` / `null` | `nil` |
| `async`/`await`, `Promise.all` | `spawn { }`, `await [t1, t2]` |
| `JSON.parse` / `JSON.stringify` | `json.parse` / `json.stringify` |
| `fetch(url).then(r => r.json())` | `http.get(url).json()` |

## Things that work differently

- **Ranges include their end.** `1..5` is 1, 2, 3, 4, 5; use `0..<5` for 0 to 4. A range always counts up; write
  `(1..5).reversed()` to count down.
- **`let` can't be changed, even by mistake.** Use `var` for anything that changes.
- **A failed `$` command stops the script.** Add `or { ... }` to carry on, or use backticks to look at `.ok`.
- **Errors you didn't expect stop the script with a clear message,** pointing at the line. There's no silent
  `undefined` or `None` creeping through: reading a field of `nil` is an error unless you write `?.`.
- **Numbers can have units.** `5.sec`, `250.ms`, `12.gb`, `90<bpm>`; adding seconds to minutes converts, adding
  seconds to megabytes is an error.
- **Exact decimals are one letter away.** `0.1d + 0.2d == 0.3d` is true (money, version numbers).
- **Tables are Lua-style:** one table can be both a list and a map, and a function in a table whose first parameter
  is `self` gets the table.
- **Built-in modules don't need importing.** `fs`, `json`, `http`, `sys`, `term` and the rest are always there;
  `import` is for your own files and to make a script's needs clear.
