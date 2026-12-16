# RBI modules

The RBIndustries modules live under `rbi`: `import rbi.rose`, `import rbi.crate`, `import rbi.weather`,
`import rbi.baafetch` (or just use `rose`, `crate`, `weather` and `baafetch`).

## rbi.rose: E_DX Rose colours

[E_DX Rose](https://github.com/Edx-X11/E_DX-Rose) 1.0.6, for terminal text.

```rbis
print(rose.pink("Hello"), rose.gold("warning"), rose.green("ok"), rose.dim("quiet"))
print(rose.color("lilac", "any palette colour"), rose.bg("night2", " on a panel "))
print(rose.banner("RBIndustries"))
print(rose.gradient("build loads, make loads", from: "bloom1", to: "lilac"))
rose.hex("pink")          // "#e7a3ad"
rose.palette              // every colour, by id
```

Every palette id works as a function (`night0`–`night4`, `petal0`–`petal3`, `bloom0`–`bloom2`, `storm`, `red`,
`amber`, `green`, `cyan`, `blue`, `sky`, `lilac`, `dusk`, `snow`), plus friendly names: `pink`/`rose`, `blush`,
`deep`, `gold`/`orange`, `text`, `bright`, `dim`, `fog`, `purple`, and roles `error`, `warn`, `ok`/`success`,
`info`, `accent`.

Colour turns itself off when the output isn't a terminal, with `--no-color`, or with `NO_COLOR=1`, so logs and pipes
stay clean. `rose.strip(text)` removes colour codes.

## rbi.crate: .rbicrate archives

Reads and writes [`.rbicrate` v1.0](https://github.com/Edx-X11/rbicrate/blob/main/spec/SPEC.md): self-verifying ZIP
archives with a SHA-256 for every file. Crates made here open in the RBI Crate app and in `rbi`, and theirs open
here.

```rbis
let c = crate.pack(p"~/Projects/my-world", p"~/Backups/my-world.rbicrate",
                   name: "My world", kind: "vrc-bundle", tags: ["vrchat"], description: "before the big change")
let report = crate.verify(c)       // {ok, problems, files, manifest, legacy}
crate.list(c)                      // files with path, size, sha256 and status
crate.info(c)                      // the manifest
crate.unpack(c, p"~/restore")      // checks everything first; refuses a crate that doesn't verify
```

`pack` follows the spec's layout (a stored `mimetype` first, the manifest, then `files/`), writes to a `.tmp` file,
verifies it and only then moves it into place. `unpack` rejects paths that try to leave the folder and stops at 8 GB
unpacked. Kinds: `generic`, `quill-doc`, `project-archive`, `mc-backup`, `rice-pack`, `vrc-bundle`. Crates in the
older rbi format are read (`report.legacy` is true).

## rbi.weather: EDX Live Weather

The same 48 places, data and "my location" service as the VRChat weather board, the desktop apps, the browser
extension and `rbi weather`.

```rbis
weather.show()                  // the place nearest your time zone, as a card
weather.show("Glasgow")
let now = weather.now("Glasgow")
print(now.temp_c, now.desc, now.forecast[0].high_c)
weather.places()                // every place's name
weather.here()                  // a rough location from your IP address (stores nothing)
```

A place has `name`, `country`, `temp_c`, `feels_c`, `humidity`, `wind_kph`, `desc`, `icon`, `is_day`, `high_c`,
`low_c` and up to three `forecast` days. Text from the network is cleaned and numbers checked, the same way the
board does it.

## rbi.baafetch

gromfetch, RBIndustries edition: your machine beside a Baa.

```rbis
baafetch.show()                 // RedBaa
baafetch.show(baa: "blue")      // BlueBaa
let info = baafetch.info()      // {user, host, os, kernel, uptime, shell, desktop, cpu, gpu, memory, rbis}
```
