# Shell and system

RBIScript is meant to replace bash for installers and system scripts, so commands are short to write and safe by
default.

## Running commands

| Form | What it does |
| --- | --- |
| `$ cmd args` | Runs the command with its output shown live. If it fails, the script stops with a `ShellError` (catchable). |
| `` `cmd` `` | Runs the command and gives back a result: `.out`, `.err`, `.code`, `.ok`, `.lines()`, `.json()`. Never throws by itself. |
| `sh.run(cmd, check: true, capture: false, cwd:, env:, input:)` | Full control. |

```rbis
$ sudo pacman -Syu
let gpu = `lspci | grep -i vga`
if gpu.ok and gpu.out.contains("NVIDIA") {
    $ sudo pacman -S --needed nvidia-open
} else if gpu.err != "" {
    print(rose.red("GPU check failed: {gpu.err}"))
}
```

Commands run through `bash -o pipefail` when bash is installed (so a failure anywhere in a pipe counts), otherwise
`sh`; on Windows without bash, `cmd.exe`. A `$` line ends at the end of the line; end a line with `\` to carry on.

### Putting values in commands

`{expr}` inside a command is **quoted for the shell**. Spaces, quotes, `$` and backticks in a value can't split the
command or run something else. A list becomes several arguments:

```rbis
var driver = "nvidia-open"
var flags = ["--needed", "--noconfirm"]
$ sudo pacman -S {flags} {driver}        // pacman -S --needed --noconfirm nvidia-open

let name = "Baa Baa"
$ echo "hello {name}"                    // works inside "..." and '...' too
```

`${HOME}` and `$HOME` are left for the shell. `{}` on its own (as in `find -exec {} \;`) stays as written.

### When a command fails

```rbis
try {
    $ make install
} catch (ShellError e) {
    print("failed with code {e.code}")
}

pkg.install("steam") or { failed += 1 }  // keep going instead of stopping
`false` or { print("handled") }          // a failed result counts as false
$ ping -c1 router or { print("offline") } // a $ line too: the block runs instead of stopping
`systemctl is-active sshd`.check()       // turn a failed result into a ShellError
```

A `ShellError` has `.code`, `.command`, `.out` and `.err`, and its message names the command.

## Interactive commands: expect

For tools that ask questions, `expect` answers them in order, like Tcl's Expect:

```rbis
expect $ sudo fdisk /dev/sdX timeout 60.sec {
    on "Command (m for help):" => send "g\n"
    on "Command (m for help):" => send "n\n"
    on "First sector"          => send "\n"
    on "Command (m for help):" => send "w\n"
}
```

Each step waits for its text (or a `regex("...")`) to appear in the output, then sends the answer or runs a block.
Output is shown as it comes; if a prompt never shows up within the timeout (30 seconds unless you set one), you get a
`TimeoutError`. The command talks through a pipe, so programs that insist on a real terminal (some password prompts)
won't answer; use their own non-interactive options for those.

## Environment variables

```rbis
let user = $USER ?? "root"
env.set("RUSTFLAGS", "-C target-cpu=native")   // seen by every command after this
env.get("EDITOR", "nano")
```

## Packages: sys.pkg

`pkg` works out the package manager: **pacman** (with **yay** or **paru** for the AUR), **apt**, **dnf**, **zypper**,
**apk**, **brew** or **winget**, plus **flatpak**.

```rbis
pkg.install(["steam", "gamemode"])          // pacman -S --needed --noconfirm ...
pkg.install("alcom-bin", aur: true)         // through yay or paru
pkg.install("nvidia-open", confirm: true)   // let pacman ask
pkg.flatpak("com.discordapp.Discord")
pkg.installed("steam")                      // true or false
pkg.remove("orphan")
pkg.update()                                // the whole system
pkg.manager()                               // "pacman", "apt", ...
pkg.aur_helper()                            // "paru", "yay" or null
```

`sudo` is added unless you're already root. A failed install is a `PackageError` (a kind of `ShellError`).

**Dry runs:** `rbis --dry-run setup.rbis` (or `RBIS_DRY_RUN=1`) prints every `$` line and package install instead of running it. Backtick commands still run, because scripts read their output to decide what to do (`lspci`, `uname -r`); keep anything that changes the system on a `$` line or in `pkg`.

## Hardware: sys.hw

```rbis
hw.gpu()        // {vendor: "nvidia", name: "GeForce RTX 4060", model: "..."} or null
hw.gpus()       // every GPU (from lspci, Windows' video controllers or system_profiler)
hw.cpu()        // {model, threads, vendor}
hw.ram()        // {total_gb, total, total_bytes}
hw.audio()      // {server: "pipewire" | "pulseaudio" | "alsa" | "windows" | "none", cards: [...]}
hw.vr()         // headsets on USB: HTC VIVE, Valve Index, Meta, Pimax, Bigscreen (Linux and Windows)
hw.usb()        // every USB device: [{name, vendor_id, product_id, usb_id}]
hw.cpu_temp()   // e.g. 54.0 celsius, or null
hw.is_laptop()
hw.is_vm()
```

GPU and VR detection on Linux use `lspci` and `lsusb` (the `pciutils` and `usbutils` packages).

## Processes

`sys.processes()` gives every process as an object you can filter, sort and stop:

```rbis
sys.processes()
    |> where(_.memory_mb != null and _.memory_mb > 500)
    |> sort_by(_.memory_mb, :desc)
    |> each { |proc| print("{proc.name}: {proc.memory_mb} MB") }
```

Each has `pid`, `name`, `command`, `user`, `cpu_time`, `cpu_percent` (its average since it started), `memory_mb`
(Linux), `kill()` (`kill(force: true)` to force) and `alive()`.

## Kernel files: @sysfs

A variable can be a file, so reading it reads the file and setting it writes it:

```rbis
@sysfs("/sys/class/backlight/intel_backlight/brightness")
var screen_brightness: int

screen_brightness = 450          // writes the file (needs permission)
```

## Files and paths

```rbis-fragment
let config = p"~/.config/rbiscript"
config.mkdir()
let file = config / "settings.json"        // '/' joins, like Python's pathlib
json.write(file, { theme: "rose" })
file.read()            file.write("text")      file.append("more")
file.exists()          file.is_dir()           file.size()
file.name   file.stem   file.ext   file.parent
config.list()          config.glob("**.json")  config.walk()
file.copy_to(p"/tmp/x")    file.move_to(p"/tmp/y")    file.delete()
fs.temp(dir: true)     fs.sha256(file)

using (log = fs.open(p"/tmp/log.txt", "w")) {
    log.write_line("closed for you at the end of the block")
}
```

Writes go to a temporary file first and then replace the original, so a crash can't leave half a file.

**Watching files:** `fs.watch` calls a block when something in a folder (or one file) is created, changed or
deleted. Several quick saves of one file count once, and the program keeps running until you `stop()` it:

```rbis
let w = fs.watch(p"~/Documents/notes", recursive: true) { |change|
    if change.kind == :changed { print("saved: {change.name}") }   // :created, :changed or :deleted
}
```

## Services

A `service` block is code that runs in the background. `rbis service install` turns each one into a real
service: a systemd unit on Linux, a scheduled task on Windows, a LaunchAgent on macOS.

```rbis
import rbi.crate

service BatteryGuard(description: "Power saving when the cable comes out", restart: :always) {
    events.on(:power_cable_unplugged) { $ powerprofilesctl set power-saver }
    events.on(:power_cable_plugged) { $ powerprofilesctl set balanced }
}

service NightlyBackup(start: at("02:30"), after: :network) {
    crate.pack(p"~/Documents", p"/mnt/backup/docs-{time.today()}.rbicrate")
}

service HeadsetHelper(start: usb(vendor: "28de")) {        // Linux: starts when a Valve headset is plugged in
    $ steam steam://rungameid/250820
}
```

| Setting | |
| --- | --- |
| `start` | `:login` (the default), `:boot` (a system service), `every(15.min)`, `at("07:30")`, or `usb(vendor: "28de", product: "2000")` (Linux; a udev rule) |
| `restart` | `:on_failure` (the default), `:always` or `:never` |
| `after` | `:network`: wait for the network first |
| `description`, `env`, `args` | what the service manager shows; environment variables (a table); words for `sys.args` |

```text
rbis service show backup.rbis            the files it would write (--for windows|macos|linux)
rbis service install backup.rbis         install and start (--dry-run to see each step; --system for root)
rbis service list                        what rbis installed, and whether it's running
rbis service status NightlyBackup        logs NightlyBackup [--follow]    start | stop | restart NightlyBackup
rbis service remove backup.rbis
```

The service runs `rbis --service Name file.rbis`, so only that block's code runs (the rest of the file, its
functions and imports, is there for it to use). Run the file directly and every service block runs where it's
written, in the foreground, so you can try it first. `sys.service()` is the name of the service that's running.

- **Linux**: user units in `~/.config/systemd/user` (they run while you're logged in; `loginctl enable-linger` keeps
  them running when you're not), or system units with `--system` and `sudo`. `every` and `at` add a `.timer`.
  Logs go to the journal (`rbis service logs`). A udev rule needs root, so rbis prints the `sudo` command for it.
- **Windows**: a scheduled task under *RBIScript* in Task Scheduler that runs as you, hidden, restarted when it
  fails. Output goes to `%LOCALAPPDATA%\RBIScript\logs`. A USB start isn't possible there: start at log-on and
  use `events.on(:usb_added)` or `:headset_connected` instead.
- **macOS**: a LaunchAgent in `~/Library/LaunchAgents`, with logs in `~/Library/Logs/RBIScript`.

`sys.services.render(file, for: :windows)` gives the files as a table (path → text), for checking them in a test.

## Capabilities: what a script may touch

A script you didn't write can be run with only the access you choose. Every file, command, web request and
environment variable rbis touches for a script is checked first:

```sh
rbis --sandbox someone-elses.rbis                               # no files, commands, network or environment
rbis --allow-read=~/Music --allow-run=ffmpeg tag-music.rbis     # read ~/Music and run ffmpeg, nothing else
rbis --allow-net=api.github.com,*.etworks.xyz --allow-env=GITHUB_TOKEN release.rbis
```

`--allow-read` and `--allow-write` take folders (and everything under them), `--allow-run` program names,
`--allow-net` host names (`*.etworks.xyz` covers the domain and its subdomains) and `--allow-env` variable names;
a flag without `=` allows anything of its kind. Any `--allow-...` flag turns the sandbox on for the kinds it
doesn't name.

Inside a script, `with caps(...)` limits one block:

```rbis
with caps(read: [p"~/notes", p"plugins"], write: [p"~/notes/out"], run: ["pandoc"], net: []) {
    import "plugins/formatter.rbis"           // whatever it does, it can only write to ~/notes/out
    formatter.build()
}
```

A kind that isn't named allows nothing, and `:all` allows anything of a kind. Limits only narrow: an inner `with` or
`--allow-...` can't give back what an outer one took away. Tasks, timers, event handlers and functions made inside
the block keep its limits wherever they run. Trying anything else is a `CapabilityError` that says what was refused
and what is allowed; `sys.caps.can(:write, path)` asks first, `sys.caps.limited()` says whether any limits are on,
and `sys.caps.describe()` lists them.

With `run` limited, a command must be one plain program from the list: `;`, `&&`, `|`, `>`, `$( )` and backticks
outside quotes are refused, so `` `echo hi; curl evil.example` `` can't sneak a second program in, and `sudo` must be listed
like any other program. Looking at a file (exists, size, listing a folder) counts as reading it, and a link inside an
allowed folder can't lead outside it.

This is RBIScript checking its own functions, not an operating-system sandbox: a program the script is allowed to
run can do whatever that program can do, which is why programs are named one at a time. For a hard boundary around
something you really don't trust, use a container or a separate user as well.

### Capability values

`with caps` takes access away; a capability value hands one piece of it back, as an ordinary value code can be
given. Code that can't touch files at all can still use a capability it's passed, and only that:

```rbis
fn index(notes: cap<Read>) {          // cap<Read, "~/notes">, cap<Write>, cap<Run, "git"> and cap<Net> ask for one
    for name in notes.list() { print(name, notes.read(name).len()) }
}

let notes = cap.read(p"~/notes")
with caps() {                         // nothing allowed...
    index(notes)                      // ...except reading ~/notes, through the capability
}
```

`cap.read(path)` and `cap.write(path)` (which can read too) have `read`, `read_lines`, `list`, `exists`, and for
write `write`, `append` and `delete`, all taking paths inside the folder; `..` or a link can't lead out of it.
`narrow("sub")` gives a smaller capability and `read_only()` a read-only one. `cap.run("git")` has
`run(args...)`, which quotes every argument, and `cap.net("api.github.com")` has `get` and `post` for that host
only. You can only make a capability for something you're allowed to do yourself, and it acts with the limits of
the code that made it, so it never grants more than its maker had. A `cap<Read, "/var/health">` parameter
accepts a capability for that folder or one above it.

## Environments: with env(...)

Nix-style: say what a block needs, and rbis makes sure it's there before the block runs.

```rbis
with env(packages: ["ffmpeg", {rg: "ripgrep"}, {fd: {apt: "fd-find", default: "fd"}}],
         vars: {RUST_LOG: "debug"}, path: [p"~/.cargo/bin"], dir: p"~/projects/rbi") {
    $ rg TODO
    $ ffmpeg -version
}
```

`packages` lists programs; when the package is named differently, `{program: "package"}`, or a table per package
manager (`pacman`, `apt`, `dnf`, `zypper`, `apk`, `brew`, `winget`, `default`). Programs already on PATH (or in
`path:`) are used as they are. Missing ones are installed with the system's package manager after asking (the
answer defaults to no); `install: true` installs without asking (as does `RBIS_YES=1`), and `install: false`
stops with an `EnvError` that says what to install. `rbis --dry-run` shows the install instead.

Inside the block, `vars` are set (a `nil` value unsets one), `path` goes in front of PATH and `dir` is the working
folder; all three are put back afterwards. With `pure: true`, only the listed programs (and any in `run: [...]`)
may run, the way a Nix shell sees only its inputs. `env.missing(packages: [...])` says what would need installing,
and `env.which("ffmpeg")` where a program is. Variables, PATH and folder are the program's, so a task running at the
same time sees them too.

## Platforms and apps (ideas from Roc)

An `app` reaches the world only through its **platforms**. It runs with no file, command, network or environment
access of its own, and it can't see the script around it (only built-ins and what its platforms offer):

```rbis
platform Notes(read: [p"~/notes"]) {          // what the platform itself may touch
    fn today() => fs.read(p"~/notes/today.md")
    fn _clean(s) => s.trim()                  // _names stay inside
}
platform Console {
    fn say(text) { print(text) }
}

app "todo" uses Notes, Console {
    say("today: " + today())                  // fine: Notes reads, Console prints
    fs.read(p"~/.ssh/id_ed25519")             // CapabilityError: the app has no files of its own
}
```

Each platform function runs with the platform's limits, so everything an app could ever do is written down in its
platforms' settings and functions, which makes an app from someone else easy to review. Functions an app passes to
a platform (callbacks) keep the app's limits. `app` is also an expression (`let r = app uses P { ... }` gives the
block's value), two platforms can't offer the same name, and `Notes.offers` lists what a platform gives.

## Kernel hooks (eBPF)

A function can run when something happens inside the Linux kernel: a file opened, a program started, a network
packet, a function in a driver. rbis turns the hooks into an eBPF program (through
[bpftrace](https://github.com/bpftrace/bpftrace)), the kernel checks it (eBPF programs can't crash the kernel or loop
forever) and runs it at each event. The filtering and counting happen inside the kernel, so only what matches comes
back to the script.

```rbis
// every file Steam opens
@kernel_hook("tracepoint:syscalls:sys_enter_openat", fields: {file: "str(args.filename)"}, comm: "steam")
fn opened(e) {
    print("{e.comm} ({e.pid}) opened {e.file}")
}

// which programs make the most system calls, counted in the kernel, every 5 seconds
@kernel_count("tracepoint:raw_syscalls:sys_enter", by: "comm", every: 5.sec)
fn busiest(counts) {
    for name in select k from k, v in counts order by v desc limit 5 { print(name, counts[name]) }
}

// files deleted by anyone but root
@kernel_hook("kprobe:do_unlinkat", filter: "uid != 0")
fn deleted(e) { print("{e.comm} deleted a file") }
```

| Part | What it does |
| --- | --- |
| the probe | where to hook: `tracepoint:category:name`, `kprobe:function`, `kretprobe:function`, `uprobe:/path:function`, `profile:hz:99`... (`sudo bpftrace -l` lists them) |
| `fields:` | extra values to read there, as bpftrace expressions: `str(args.filename)`, `args.flags`, `retval`, `kstack` |
| `comm:`, `pid:` | only this program or process |
| `filter:` | any bpftrace condition: `"uid != 0 && args.flags & 1"` |
| `@kernel_count(..., by:, every:)` | count in the kernel by a key (default `comm`), and call the function with the totals every so often |

Every event has `comm` (the program's name), `pid` and `uid`, plus the fields you asked for. Hooks start once the top
of the script has run, and the script keeps running while they're on; `kernel.stop()` ends them. `kernel.script()`
shows the program rbis will load, `kernel.hooks()` lists the hooks, and `rbis --dry-run` prints the program
instead of loading it.

Loading eBPF needs root, so rbis runs bpftrace with `sudo` when the script isn't root (you're asked for your password
as usual), and it needs bpftrace installed (`sudo pacman -S bpftrace`, or wrap the script in
`with env(packages: ["bpftrace"]) { }`). Kernel hooks are Linux only, and like other native code they're off under
`--sandbox` unless `--allow-native` is given.

## sys

`sys.os` (`"linux"`, `"windows"`, `"macos"`), `sys.arch`, `sys.args`, `sys.user`, `sys.home`, `sys.pid`,
`sys.cpu_count`, `sys.hostname()`, `sys.cwd()`, `sys.is_root()`, `sys.uptime()`, `sys.processes()`,
`sys.script()`, `sys.exit(code)` (or just `exit(code)`), `sys.is_linux` / `is_windows` / `is_mac`, `sys.version`.
