# Language guide

RBIScript takes Python's ease, C#'s and Java's structure, and good ideas from Rust, TypeScript, Ruby, Lua, Go,
Swift, Janet, Erlang and VRChat's Udon. Everything on this page runs in `rbis` today.

## Comments and lines

```rbis
// a line comment
/* a block comment /* that can nest */ */
let a = 1; let b = 2      // ';' puts two statements on one line
let total = a +
    b                     // a line ending in an operator carries on
let names = users
    .where(u => u.active) // so does a line starting with '.'
    .select(u => u.name)
```

## Values

| Kind | Examples |
| --- | --- |
| Int (64-bit, overflow is an error) | `42`, `1_000_000`, `0xff`, `0b1010` |
| Float | `3.14`, `2.5e3` |
| Dec (exact decimal) | `12.50d`, `0.1d + 0.2d == 0.3d` |
| String | `"hi {name}"`, `$"also {name}"`, `'raw {not interpolated}'`, `"""several lines"""` |
| Bool, null | `true`, `false`, `null` |
| Symbol | `:pending`, `:active` |
| Path | `p"~/.config/rbiscript"` |
| List | `[1, 2, 3]` |
| Tuple | `(1, "two")` |
| Table | `{hp: 100, "name": "x"}`, `{"Hero", "Companion", hp: 100}` |
| Range | `1..10` (includes 10), `0..<10` (stops at 9) |
| Units | `72<bpm>`, `5.sec`, `250.ms`, `10.frames` |

Strings take `{expr}` anywhere, even with strings inside: `"{user ?? "Guest"}"`. A brace that doesn't close, or
JSON-looking text like `"{\"a\": 1}"`, stays as it is; `\{` always means a literal brace.

## Variables and types

Types are optional. Where you write one it's checked whenever a value arrives.

```rbis
let id = 101                 // can't change
var score: Int = 0           // can change, must stay an Int
int lives = 3                // C#/Java style: also a var
list<string> tags = ["os"]   // generic types work in both styles
const MAX = 500

let [first, second] = [1, 2]       // unpacking
let (lo, hi) = (3, 9)
```

Changing a `let` is an error, and so is giving a typed variable the wrong kind of value:

```text
── TypeError in demo.rbis:7 ────────────────────────────────────
Can't change 'locked': it's a let.

  7 │ locked = 30
    │ ^^^^^^

hint: Declare it with var locked: Int (or Int locked) if it needs to change.
```

**Types you can write:** `Int`, `Float`, `Dec`, `String`, `Bool`, `Symbol`, `Path`, `Fn`, `Any`, `list<T>`,
`map<K, V>`, `(A, B)`, `T?` (may be null), `A | B` (either), `"light" | "dark"` (exact values),
`T!E` (a result that may fail with E), `Int<bpm>` (a unit), `Int in 25..240` (a range), the sized
`u8 u16 u32 u64 i8 i16 i32 i64`, and your own classes, structs, enums, interfaces and `type` aliases. A type name
RBIScript doesn't know (`GameObject`, say) is accepted as is, so sketches for other engines still run.

```rbis
type ID = Int | String
type Theme = "light" | "dark" | "system"
type HumanBPM = Int in 25..240

var pulse: HumanBPM = 72
pulse = 900               // RangeError: 'pulse' must be in 25..240 (HumanBPM), but got 900.
```

## Functions

```rbis
fn greet(String user, bool excited = false) -> String {
    return excited ? "HELLO, {user.upper()}!" : "Hello, {user}."
}
fn add(a: Int, b: Int) => a + b          // one expression
fn mixed(string label, value: Int = 1) => "{label}: {value}"   // both styles at once

greet("rbi", excited: true)              // named arguments
fn total(...nums) => nums.sum()          // the rest of the arguments, as a list
```

Return types go after `:` or `->`. A function whose last statement is an expression returns it.

**Lambdas:** `x => x * 2`, `(a, b) => a + b`, `fn(x: Int) { ... }`, Ruby-style blocks `{ |item| ... }`, and
`_` placeholders: `users.where(_.active)` is `users.where(u => u.active)`. After `=>`, `{ ... }` is a block of
statements, except that `{name: value, ...}` is a table, so `users.map(u => {name: u.name, age: u.age})` gives
tables back.

```rbis
5.times { |i| print("Attempt #{i}") }
users.each { |user| user.notify("Welcome!") }
[1, 2, 3].map(_ * 10)                    // [10, 20, 30]
```

## Pipelines

`x |> f(a)` calls `f(x, a)`. If there's no function called `f`, it calls the method instead: `x.f(a)`.

```rbis
let avg_resting_bpm = raw_heart_samples
    |> filter(_ < 100)
    |> drop_outliers(2)     // your own function
    |> avg()
    |> round()
```

## Control flow

```rbis-fragment
if cpu > 80 { warn() } else if cpu > 50 { note() } else { relax() }
retry() unless connected                 // postfix if / unless
return early() if user == null

for item in items { ... }
for i, item in items { ... }             // with the position
for key, value in table { ... }
for i in 0..<10 { continue if i % 2 == 0 }
while running { ... }
loop { break if done() }

let label = cond ? "yes" : "no"
let size = match n {
    0 => "none",
    1..9 => "a few",
    x if x < 100 => "lots ({x})",
    _ => "loads"
}
```

Comprehensions: `[x * x for x in nums if x % 2 == 0]`, `[k for k, v in pairs]`, and for tables
`{name: score * 2 for name, score in scores}`.

Comparisons chain, Python-style: `0 <= volume <= 100` means `0 <= volume and volume <= 100`, with `volume` worked
out once.

Slices take any of start, end and step: `xs[1:3]`, `xs[2:]`, `xs[:-1]`, `xs[::2]` (every other item) and
`xs[::-1]` (reversed). They work on lists, tuples and strings.

Ranges count up: `1..5` is 1 to 5, `0..<5` is 0 to 4, and a range whose end comes first is empty, so
`for i in 1..<len(xs)` is safe on an empty list. To count down, say so: `(1..5).reversed()`, `5.down_to(1)` or
`(10..1).step(-3)`. `range(a, b, step)` works like Python's.

Numbers compare the way maths does: `0.0 == -0.0`, and `NaN` isn't equal to, smaller or bigger than anything,
itself included (sorting still puts it in one fixed place).

## Collections

Lists have the methods you'd expect, plus C# LINQ names:

```rbis
let top = users
    .where(u => u.is_active)
    .order_by(u => u.score)          // order_by_desc, sort_by(f, :desc)
    .select(u => u.name)
```

`map select filter where reject reduce each each_with_index sort sorted sort_by order_by order_by_desc reverse
reversed join sum min max avg any all none first last find find_index take skip take_while distinct group_by
partition chunk flatten zip slice push pop insert remove contains index_of count len copy shuffled random decode`
(`decode()` turns a list of bytes into text: `[82, 66, 73].decode()` is `"RBI"`; `"RBI".bytes()` goes the other way).

Tables are Lua-style: one value can be a list and a map at once, and a function stored in a table gets the table as
`self` when its first parameter is called `self`:

```rbis
var player = {
    "Hero", "Companion",        // player[0], player[1]
    hp: 100,
    heal: fn(self, amount: Int) { self.hp += amount }
}
player.heal(25)
```

Tables have `keys values items get has set remove merge each map_values filter to_json`.

## Queries

When a chain of `where`/`order_by`/`select` gets long, write it as a query instead. It reads like SQL, works on
anything you can loop over (lists, ranges, tables, channels' results) and gives back a list:

```rbis
let adults = select p.name from p in people where p.age >= 18 order by p.age desc   // ["Rue", "Maddie", ...]

let rows = select p.name, p.age from p in people order by p.age limit 3
// [{name: "Ash", age: 17}, {name: "Kit", age: 19}, {name: "Maddie", age: 27}]

let towns = select g.key, people: g.count
    from p in people
    group by p.city into g
    having g.count >= 2
    order by g.count desc, g.key
```

The clauses run in this order: `from` (with `where`), `group by ... into` (with `having`), `order by`, `limit`,
`offset`, then the columns. One column gives a list of plain values; several columns, or one with a name
(`select who: p.name`), give a list of tables named after each column's last field. `select distinct` drops repeats,
`from k, v in table` and `from i, x in list` work like `for`, `order by` sorts by several keys (`asc` or `desc`
each) and keeps ties in their original order, and missing (`nil`) keys sort last. Each group has `key`, `items`
and `count`. The clause words are only keywords inside a query, so `.where(...)`, `.select(...)` and a variable
called `limit` still work.

## Earlier values: pre

`pre(x)` is the value `x` had before its latest change (from Lucid, where every variable is a stream of values).
Before `x` has changed, it's `nil`, or the second argument:

```rbis
var reading = 0
for r in [3, 5, 4, 8] {
    reading = r
    if reading > pre(reading, 0) { print("going up") }
}
```

## Dialects (ideas from Rebol)

A quoted block, `#[ ... ]`, holds words that don't mean anything yet. A **dialect** gives them a meaning: a little
language that reads like what it describes.

```rbis
dialect Lights {
    var log = []
    turn (state: Word) (rooms: Word...) => { for r in rooms { log.push("{r.name}: {state.name}") } }
    dim (room: Word) to (level: Int) => log.push("{room.name}: {level}%")
    on end => log
}

let done = Lights #[
    turn on kitchen hall
    dim bedroom to 30
]
// ["kitchen: on", "hall: on", "bedroom: 30%"]
```

Inside `#[ ]`, bare words stay words (they're symbols: `kitchen` is `:kitchen`), numbers, strings and units are
values, `(expr)` is worked out when the block is made (so `(player.hp)` reads a variable), `{ ... }` is code to run
later (`{ |on| ... }` takes parameters), and a nested `[ ... ]` is another block. Operators such as `>` and `..` are
words too. Writing `Name #[ ... ]` calls `Name` with the block, like `Name(#[ ... ])`.

Each phrase is a pattern and what to do when a line fits it:

| Part | Matches |
| --- | --- |
| `allow` | that word |
| `(port: Int)` | one value of that type: `Int`, `Float`, `Number`, `String`, `Bool`, `Word`, `Block`, `Code`, `Word \| String`... |
| `(rooms: Word...)` | one or more, as a list |
| `from?`, `(zone: Word)?` | the part can be left out (a slot left out is `nil`) |

A block is read a line at a time: phrases are tried in order and the first that fits the start of the line wins;
several phrases can share a line, and none spans two. A slot never takes a word that starts a phrase, so
`#[allow 22 allow 80]` reads as two phrases. The dialect's `let`s, `var`s and `fn`s start fresh for every block;
`on start` runs first and `on end` gives the result (with `results`, the values the phrases gave); without
`on end`, the result is that list (`nil`s left out). Inside a phrase, `run(block)` reads a nested block with the
same state. A line that fits nothing is a `DialectError` that shows the line and says what the closest phrase
wanted. `Name.phrases()` lists the phrases. Blocks have `len`, `items`, `rows` (the items line by line), `words`,
indexing and every list method.

rbis ships two dialects, written in RBIScript: `net.rules` (firewall rules, see Standard Library) and `ui.render`
(view pieces).

## Structs, classes and interfaces

```rbis
struct Player {
    name: String,
    hp: Int = 100
}
impl Player {
    fn take_damage(mut self, amount: Int) { self.hp -= amount }    // has self: a method
    fn hero(name: String) => Player { name: name, hp: 150 }       // no self: Player.hero(...)
}
let p = Player { name: "Rbi" }        // or Player("Rbi") or Player(name: "Rbi")

interface Authenticatable {
    fn login(password: String) -> Bool
}

class User implements Authenticatable {
    pub name: String { get; set; }    // C#-style property
    pub id: Int { get; }              // read-only outside init
    priv password_hash: String        // only User's own methods can see it

    init(name: String, password: String) {
        self.name = name
        self.id = 7
        self.password_hash = hash(password)
    }

    fn login(password: String) -> Bool => hash(password) == password_hash
}
let u = new User("maddie", "baa")     // `new` is optional
```

Inside methods, fields can be used by name (`hp -= 1`) or through `self`/`this`. Classes extend one class
(`class Sheep : Animal`) and call `super.init(...)` and `super.method()`. A class that names an interface must
have its methods, or declaring it fails. Interfaces also match by shape, TypeScript-style: any object or table
with a `message` field passes as `Loggable { message: String }`. Structs compare by value; classes by identity.

## Enums and match

```rbis
enum NetworkState {
    Connected(ip: String),
    Disconnected,
    Error(code: Int, msg: String)
}

match state {
    Connected(ip)    => print("Online at {ip}"),
    Disconnected     => print("Reconnecting..."),
    Error(404, _)    => print("Not found"),
    Error(code, msg) => print("Error {code}: {msg}")
}
```

Variants are reached as `NetworkState.Connected("10.0.0.2")`, or by bare name when that name is free. Values
carry their fields (`state.code`), `.variant` and `.ordinal`. `for c in Colour { }` loops over simple variants.

Patterns: `_`, literals, ranges (`1..9`, `"a".."m"`), `:symbols`, `A | B`, `Variant(p, q)`, `[a, b, ..rest]`,
`Int n` (a type test that binds) and guards (`x if x > 3`).

## Strings and escapes

`"..."` strings fill in `{expr}` pieces and understand the escapes `\n \t \r \e \0 \a \b \f \v \u{1F411}
\u00e9 \\ \" \{ \}`. Any other backslash-letter, like `"\d"`, is a mistake RBIScript points out instead of
quietly dropping the backslash. `'...'` strings keep every character as it is, which suits regexes:
`regex('\d+')`.

## Null safety

```rbis
var nickname: String? = null
nickname ?? "Guest"          // a default
nickname?.upper()            // null instead of an error
items?[0]
```

## Concurrency

```rbis
let a = spawn http.get("https://example.com")       // runs in the background
let b = spawn http.get("https://example.org")
let [r1, r2] = await [a, b]

let ch = chan<Int>(buffer: 10)                       // Go-style channel
spawn { for i in 1..5 { ch <- i }; ch.close() }
for v in ch { print(v) }
let v = ch.recv(timeout: 2.sec) or { "nothing yet" }  // TimeoutError when it's quiet
ch.try_recv()                                        // a value that's already waiting, or null

let talk = coroutine {                               // Lua-style coroutine
    yield("Hello, traveler!")
    yield("What brings you here?")
    return "Safe travels."
}
talk.resume()                                        // "Hello, traveler!"
talk.status                                          // :ready, :suspended or :done

after 5.sec => print("later")                        // a delay (returns a timer: .cancel())
loop { check(); after 1.sec => continue }            // pause a loop
sleep(250.ms)
```

Tasks, timers and coroutines take turns on one lock (like Python), so lists and objects are never half-changed.
Anything that waits (a command, a download, `sleep`, a channel, `await`) lets the others run meanwhile. A program
waits for its `after` timers before it ends.

Supervisors restart tasks that fail; see [[Behaviors, scripts and views|Behaviors-Views-and-States]].

## Parsing with PEGs

`peg { }` builds a parser from readable pieces (ideas from Janet), instead of a regex:

```rbis
let sensor = peg {
    bpm: capture(digits),
    space, "bpm", space,
    status: "[" + capture(word) + "]"
}
let data = sensor.match("78 bpm [resting]")
data.bpm        // "78"
data.status     // "resting"
```

Pieces inside a `peg { }` are joined in order. `name: piece` names what it captures (or, with no `capture`, the
text it matched). `+` joins, `|` tries each option in turn, `p * 3` repeats exactly, and `!p` means "not followed
by p".

| Pieces | |
| --- | --- |
| Text | `"bpm"`, `lit("x")` |
| Characters | `digit digits letter letters alnum word upper lower hex any` |
| Spacing | `space` (spaces or tabs), `spaces` (any whitespace), `ws` (maybe none), `newline`, `eol`, `end` |
| Ready-made | `int number quoted ipv4 line rest` |
| Combinators | `capture(p) many(p) some(p) opt(p) between(min, max, p) until(p) ahead(p) sep_by(p, sep) one_of(a, b) set("abc") range("a", "z") re("regex")` |

A match gives a table: named captures by name, unnamed ones in order (`m[0]`, `m[1]`, or `m.list`), plus
`matched` and `at`.

| Method | What it does |
| --- | --- |
| `p.match(text)` | The whole text must match (`partial: true` for just the start); null if it doesn't |
| `p.test(text)` | true or false |
| `p.find(text)` | The first match anywhere |
| `p.find_all(text)` | Every match |
| `p.replace(text, with)` | Replace every match with text, or with what a function returns for it |

Matching is PEG-style: options are tried in order and the first that fits wins, and repetition takes as much as it
can.

## Units of measure

```rbis
let bpm = 72<bpm>
var steps = 4_250<steps>
steps += 1_000<steps>
bpm + steps            // TypeError: Can't add <steps> to <bpm>.
5.sec + 500.ms         // 5.5 sec: time units convert
(90.sec).min           // 1.5 min
var heart: Int<bpm> = 60    // a plain number takes the unit
```

Time units: `ms sec min hr day week frames` (60 frames a second), and spelled out: `2.seconds`, `30.minutes`,
`1.hour`, `3.days`.

Data sizes convert too: `b kb mb gb tb` count in 1000s (the way disks are sold) and `kib mib gib tib` in 1024s
(the way memory is counted). `12.5.gb + 400.mb` is `12.9 gb`, `1.gib.to(:mib)` is `1024 mib`, `2.gb / 500.mb` is
`4.0`, and `1.gb > 900.mb` is true. Mixing kinds (`5.sec + 1.gb`) is a `TypeError`.

## Exact decimals

`12.50d + 0.25d` is exactly `12.75`, for money and doses where floats round. `dec(x)` converts, `type_of` says `Dec`.

## Imports

```rbis
import sys.pkg                  // a standard module
import rbi.rose
import sys.shell as sh
import "./helpers.rbis" as h    // another file: its top-level names
```

The standard modules are also available without importing; `import` makes it clear what a script uses. See
[[Standard Library]] and [[RBI Modules]].

## Low-level code: C functions, memory and layouts

RBIScript can call C libraries and work with raw memory, the way Rust and Zig do: the dangerous parts sit inside
`unsafe { }` blocks so the rest of the program stays safe.

### Calling C

Declare the function with its C types, then call it inside `unsafe`:

```rbis
extern "c" fn strlen(s: string): u64       // "c" is the C library
extern "m" fn hypot(x: f64, y: f64): f64   // libm: "m" finds libm.so.6, libm.dylib or m.dll
extern "c" fn getenv(name: string): string

unsafe {
    print(strlen("héllo"))                 // 6 (bytes)
    print(hypot(3.0, 4.0))                 // 5.0
    print(getenv("HOME"))                  // a C string comes back as a String (nil for NULL)
}
```

C types are `i8`-`i64`, `u8`-`u64` (unsigned values come back as positive numbers), `f32`, `f64`, `bool`,
`string` (a `char*`: a String goes in as UTF-8 with a NUL, and comes back read up to its NUL) and pointers (`*u8`,
`*mut i32`; `nil` is NULL). A library is `"c"`, a short name (`"m"`, `"sqlite3"`), a file name (`"libm.so.6"`) or a
full path. Calling one outside `unsafe` is an `UnsafeError`; a missing function or library is a `NativeError`.

### Memory

```rbis
let p = mem.alloc(4, of: "i32")            // 4 i32s, zeroed: *mut i32
unsafe {
    *p = 7                                 // the first
    p[1] = -3                              // the second
    (p + 2)[0] = 100                       // pointer arithmetic counts items, not bytes
    print(*p, p[1], mem.bytes(p, 8))
}
mem.free(p)
```

A lambda written inside `unsafe { }` is unsafe too (like a Rust closure), so `unsafe { names.map(n => strlen(n)) }`
works; a function written outside stays safe wherever it's called from.

`mem.alloc(bytes)` or `mem.alloc(n, of: "type")`, `mem.free(ptr)`, `mem.cstring("text")` (a NUL-terminated copy),
`mem.string(ptr)`, `mem.bytes(ptr, n)`, `mem.size_of("u16")` and `mem.regions()` (what rbis knows). `p as *mut u8`
looks at the same memory as another type.

rbis only reads and writes memory it knows: blocks from `mem.alloc` and layouts, and memory C code handed over that
you mark with `mem.view(ptr, bytes)` (inside `unsafe`, because you're vouching for it). Reading past the end of a
block, after `mem.free`, or at a hardware address such as `0xb8000` is a `MemoryError` that says what went wrong,
not a crash. A program on an operating system can't reach hardware addresses anyway; that needs code running
without one (see the roadmap).

### Layouts

A `layout` says how bytes sit in memory, like a C struct: fields are aligned to their size unless the layout is
`packed`, and bit fields name ranges inside a field (lowest bit first):

```rbis
layout Header packed {
    magic: u32
    version: u8
    flags: u8 { ready: 1, error: 1, mode: 3 }
    name: char[16]                         // char[n] reads and writes as a string
}

let h = Header.new(magic: 0x52424921, version: 2)
h.ready = 1
h.mode = 5                                 // 9 would be a ValueError: mode is 3 bits
h.name = "rbis"
print(h.to_table(), Header.size, Header.offset_of("name"))
```

`Name.new(field: value, ...)` allocates one, `Name.at(ptr)` reads memory that's already there (inside `unsafe` when
it came from C), and `.ptr` is its address to pass to C. `Name.fields()` lists each field's type, offset and size,
and `.free()` gives the memory back. `examples/native.rbis` fills a `struct utsname` with `uname()`.

### Limits

Native code can step around every other limit, so `rbis --sandbox`, `with caps(...)` and apps refuse `extern`
calls, `mem.alloc` and the rest unless native code is allowed: `--allow-native` or `caps(native: true)`.

### Assembly: asm!

`asm!` runs x86-64 assembly (Intel syntax) inside `unsafe`. Arguments arrive in `rdi`, `rsi`, `rdx`, `rcx`, `r8`
and `r9`, and the answer is whatever is in `rax` at the end:

```rbis
unsafe {
    print(asm!("mov rax, rdi; add rax, rsi", 2, 3))           // 5

    let sum_to = asm.fn("""
        xor eax, eax
        test rdi, rdi
        jz done
    again:
        add rax, rdi
        dec rdi
        jnz again
    done:
    """)
    print(sum_to(100))                                        // 5050

    print(asm!("popcnt rax, rdi", 0b1011_0111))               // 6 bits set
    let ticks = asm!("rdtsc; shl rdx, 32; or rax, rdx")       // the CPU's cycle counter
}
print(asm.hex("mov rax, rdi; add rax, rsi"))                 // 48 89 f8 48 01 f0 c3 (works anywhere)
```

rbis has its own assembler, checked byte for byte against GNU `as`. It knows `mov`, `add`, `sub`, `and`, `or`, `xor`,
`adc`, `sbb`, `cmp`, `test`, `xchg`, `imul`, `inc`, `dec`, `neg`, `not`, the shifts and rotates, `bswap`, `popcnt`,
`lzcnt`, `tzcnt`, `cmovCC`, `jmp` and every `jCC` to labels (`name:`), `cpuid`, `rdtsc`, `pause`, `nop` and `ret`,
on 64-bit (`rax`) and 32-bit (`eax`) registers, with comments after `//` or `#` and `;` between instructions.

It's deliberately the part of x86-64 that can't hurt the program around it:

- **No memory operands** (`[rdi]`): code works on registers and numbers, so it can't read or write memory it
  doesn't own. Pass values in and return them in `rax`.
- **The stack is looked after.** `rsp` and `rbp` are off limits and there's no `push` or `pop`. Callee-saved
  registers the code changes (`rbx`, `r12`-`r15`, and `rbx` for `cpuid`) are saved and put back automatically.
- **No division**, because dividing by zero would stop the whole program; no system calls (`syscall`, `int`), which
  would go around every check rbis makes (use `extern` instead).
- **Privileged instructions** (`hlt`, `cli`, `in`, `out`, moves to control registers...) are refused with an
  explanation: the CPU stops any program that isn't the kernel from running them.

Code runs on Linux on x86-64: rbis maps memory for it as writable, copies the code in, then switches it to
executable (never both at once). Elsewhere `asm.supported()` is false and `asm!` says why, but `asm.bytes` and
`asm.hex` still show the machine code. A mistake is an `AsmError` naming the line. Like all native code, `asm!` is
off under `--sandbox` and `with caps` unless native code is allowed.

### Kernels

Code that runs with no operating system (a kernel) is compiled instead of interpreted: `rbis build` turns the
systems part of the language into machine code that Limine boots on UEFI and BIOS. See
[Bare Metal and Kernels](https://script.etworks.xyz/bare-metal.html). Reading C headers with `#include` isn't offered:
declare the functions you need with `extern`. Casts like `300 as u8` (44) and `-1 as u16` (65535) work everywhere.

## A program's entry point

Top-level code runs from top to bottom. If the file also defines `fn main(args)`, it's called afterwards with
`sys.args`, C#/Java style.
