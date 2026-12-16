# Errors and testing

## Friendly errors

Every error says what went wrong, shows the line with the exact spot underlined, and suggests a fix:

```text
── TypeError in health.rbis:3 ──────────────────────────────────
'b' should be Int, but got String ("not a number").

  3 │     let b: Int = "not a number"
    │                  ^^^^^^^^^^^^^^

called from: check_both (health.rbis:3)
```

Unknown names suggest the closest match (`Did you mean 'steps'?`), and syntax errors point at the token that didn't
fit.

## Error kinds

`Error` is the root. Under it: `IOError` (with `FileNotFound`, `HttpError` and `CrateError`), `ShellError`
(with `PackageError`), `TypeError`, `NameError`, `ValueError` (with `JsonError` and `RangeError`), `IndexError`,
`KeyError`, `MathError`, `TimeoutError`, `UnsupportedError`, `AssertError`, `ImportError` and `ChannelError`.
Every error has `.kind`, `.message` and `.hint`; some carry more (`ShellError` has `.code`, `.out` and `.err`).

## Handling errors

```rbis
try {
    risky()
} catch (ShellError e) {           // a kind and its children
    print("command failed: {e.code}")
} catch (e: IOError) {             // the other way round works too
    print(e.message)
} catch (e) {                      // anything else
    print(e.kind, e.message)
} finally {
    cleanup()
}

throw ValueError("bad input")      // a built-in kind
throw "just text"                  // an Error with this message
throw QuotaError(3)                // your own class (catch (QuotaError q) gets the object back)
```

### `?` and `or`, without try/catch

A function can say what it may fail with: `-> Config!IOError`. Errors travel up by themselves; `?` marks the spots
where you expect them, Rust-style:

```rbis
fn read_config(String path) -> Config!IOError {
    let raw = fs.read(path)?
    return Config { name: json.parse(raw)?.name }
}

let cfg = read_config("app.json") or {
    print("Using default config: {error.message}")   // `error` is the error, if there was one
    Config.default()
}
```

`x or { ... }` runs the block when `x` throws, or gives `false`, `null`, a failed command result or an error value.
The block's last expression is the result.

### defer

`defer` runs code when the function ends, however it ends (last defer first):

```rbis
fn write_vga() {
    let lock = VGA_MUTEX.lock()
    defer lock.unlock()
    ...
}
```

## Testing

`rbis test` runs every `.rbis` file under `tests/` (or the paths you give it):

1. **The file runs**: it passes if it finishes without an error.
2. **Its output matches**: if `name.out` sits next to `name.rbis`, the printed output must match it.
3. **Its error matches**: if `name.err` sits next to it, the file must fail and every line of `name.err` must
   appear in the error report.
4. **Its tests pass**: `test "..." { }` blocks and `@test` functions in the file run one by one.

```rbis
fn is_valid_bpm(int bpm) => bpm >= 25 and bpm <= 240

test "BPM range validation" {
    assert(is_valid_bpm(72))
    assert(!is_valid_bpm(-5))
    assert_eq(is_valid_bpm(300), false)
}

@test
fn parsing_fails_cleanly() {
    let e = assert_throws(() => int("12a"))
    assert_eq(e.kind, "ValueError")
}

bench "string building" {
    "rose".repeat(1000).upper()
}
```

```text
$ rbis test
✓ tests/health.rbis
✓   health.rbis › BPM range validation
✓   health.rbis › parsing_fails_cleanly

✓ 3 passed, 0 failed (1 file, 140 ms)
```

`test` and `bench` blocks don't run during a normal `rbis file.rbis`. `rbis test --bench` also runs each `bench`
block for about a second and reports the time per run. A `name.args` file gives the script command-line arguments.
