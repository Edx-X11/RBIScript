# Cookbook

Short, complete answers to jobs people actually do. Each recipe is a whole script you can copy into a `.rbis` file
and run, and each one passes `rbis check` (the CI checks every code block on this wiki). Change the paths and names
to suit you.

**Files and folders:** [Find the biggest files](#find-the-biggest-files) ·
[Sort a Downloads folder](#sort-a-downloads-folder) · [Back up a folder as a .rbicrate](#back-up-a-folder-as-a-rbicrate) ·
[Do something when files change](#do-something-when-files-change) · [Rename files in order](#rename-files-in-order) ·
[Clean old files](#clean-old-files)

**System:** [Set up a fresh Arch install](#set-up-a-fresh-arch-install) ·
[Install the right graphics driver](#install-the-right-graphics-driver) · [Warn when the disk fills up](#warn-when-the-disk-fills-up) ·
[Stop a stuck program](#stop-a-stuck-program) · [Count pending updates](#count-pending-updates) ·
[Make sure tools are installed](#make-sure-tools-are-installed)

**Text and data:** [Read a log with a grammar](#read-a-log-with-a-grammar) · [CSV to JSON](#csv-to-json) ·
[Report from JSON with a query](#report-from-json-with-a-query) · [Count words](#count-words)

**Web:** [Call a JSON API](#call-a-json-api) · [Download a file](#download-a-file) ·
[Post to a Discord webhook](#post-to-a-discord-webhook) · [Wait for the network](#wait-for-the-network)

**VRChat and Steam:** [Find your VRChat logs](#find-your-vrchat-logs) · [Is a VR headset plugged in?](#is-a-vr-headset-plugged-in) ·
[Back up a Unity world project](#back-up-a-unity-world-project)

**Running things:** [Do several things at once](#do-several-things-at-once) · [Retry with a wait](#retry-with-a-wait) ·
[Run every morning](#run-every-morning) · [Remember a value between runs](#remember-a-value-between-runs)

**Talking to people:** [A menu](#a-menu) · [Ask before anything risky](#ask-before-anything-risky) ·
[A progress bar](#a-progress-bar) · [A small window](#a-small-window)

**Safety:** [Run a plugin with limits](#run-a-plugin-with-limits) · [A config file as a little language](#a-config-file-as-a-little-language)

---

## Files and folders

### Find the biggest files

```rbis
// The 10 biggest files under a folder (default: your home).
let root = sys.args.first() == nil ? fs.home() : p"{sys.args[0]}"
// fs.walk gives every file under a folder as {path, name, size, bytes, modified}
let biggest = select f from f in fs.walk(root) order by f.bytes desc limit 10
for f in biggest {
    print("{f.size.to(:mb).value.round(1).to_string().pad_left(8)} MB  {f.path}")
}
```

### Sort a Downloads folder

```rbis
// Moves files into Pictures/, Videos/, Archives/... by extension. --dry shows what it would do.
let downloads = fs.home() / "Downloads"
let dry = sys.args.contains("--dry")
if !fs.exists(downloads) {
    print("no {downloads} here")
    sys.exit(0)
}
let kinds = {
    Pictures: ["png", "jpg", "jpeg", "gif", "webp"],
    Videos: ["mp4", "mkv", "webm", "mov"],
    Archives: ["zip", "7z", "tar", "gz", "rar", "rbicrate"],
    Documents: ["pdf", "docx", "odt", "txt", "md"],
}
for f in fs.list(downloads).filter(f => fs.is_file(f)) {
    let ext = f.ext.lower()
    for folder, exts in kinds {
        if exts.contains(ext) {
            let to = downloads / folder / f.name
            print("{f.name} → {folder}/")
            if !dry { fs.move(f, to) }
            break
        }
    }
}
```

### Back up a folder as a .rbicrate

```rbis
// A self-checking archive with today's date in the name; keeps the newest 5.
import rbi.crate

let source = fs.home() / "Documents" / "notes"
let backups = fs.home() / "Backups"
fs.mkdir(backups)
let name = "notes-{time.today()}.rbicrate"
let c = crate.pack(source, backups / name, name: "Notes", kind: "generic", description: "daily backup")
let check = crate.verify(c)
print(check.ok ? "✓ {name}: {check.files.len()} files" : "✗ {name}: {check.problems}")

let old = select f from f in fs.glob(backups / "notes-*.rbicrate") order by f.name desc offset 5
for f in old { fs.delete(f) }
```

### Do something when files change

```rbis
// Rebuild whenever a .md file in the folder changes (Ctrl+C to stop).
let folder = p"."
fs.watch(folder, recursive: true) { |e|
    if e.path.ext == "md" {
        print("{e.kind}: {e.name}")
        `echo rebuild here`            // your build command
    }
}
print("watching {folder}...")
```

### Rename files in order

```rbis
// photo.jpg, IMG_0042.jpg ... → trip-001.jpg, trip-002.jpg ... (sorted by name). --dry to preview.
let folder = p"{sys.args.first() ?? "."}"
let prefix = sys.args.len() > 1 ? sys.args[1] : "photo"
let dry = sys.args.contains("--dry")
let photos = select f from f in fs.list(folder) where ["jpg", "jpeg", "png"].contains(f.ext.lower()) order by f.name
for i, f in photos {
    let to = folder / "{prefix}-{(i + 1).to_string().pad_left(3, "0")}.{f.ext.lower()}"
    print("{f.name} → {to.name}")
    if !dry { fs.move(f, to) }
}
```

### Clean old files

```rbis
// Delete files in a cache folder that haven't changed for 30 days.
let cache = fs.home() / ".cache" / "my-app"
let cutoff = time.format("yyyy-MM-dd", time.ms() - 30.day.to(:ms).value)   // a date to compare with
if fs.exists(cache) {
    for f in fs.walk(cache).filter(f => f.modified[0:10] < cutoff) {     // modified is an ISO date and time
        print("removing", f.path)
        fs.delete(f.path)
    }
}
```

## System

### Set up a fresh Arch install

```rbis
#!/usr/bin/env rbis
// Packages, AUR packages and a few settings for a new machine. Run with --dry-run first.
import rbi.rose

let packages = ["base-devel", "git", "firefox", "steam", "obs-studio", "blender", "pipewire-pulse"]
let aur = ["alcom-bin", "vrcx-bin"]

print(rose.pink("updating"))
pkg.update()

print(rose.pink("installing {packages.len()} packages"))
pkg.install(packages)

if pkg.aur_helper() == nil {
    print(rose.gold("no AUR helper yet: installing paru"))
    $ git clone https://aur.archlinux.org/paru-bin.git /tmp/paru-bin
    $ cd /tmp/paru-bin && makepkg -si --noconfirm
}
pkg.install(aur, aur: true)

$ sudo systemctl enable --now bluetooth
print(rose.green("done ✿"))
```

### Install the right graphics driver

```rbis
let gpu = hw.gpu()
match gpu?.vendor {
    "nvidia" => pkg.install(["nvidia-open", "nvidia-utils", "lib32-nvidia-utils"]),
    "amd" => pkg.install(["mesa", "vulkan-radeon", "lib32-vulkan-radeon"]),
    "intel" => pkg.install(["mesa", "vulkan-intel"]),
    _ => print("no graphics card found (a virtual machine?)"),
}
```

### Warn when the disk fills up

```rbis
// As a service it checks every 30 minutes: rbis service install disk-alert.rbis
service DiskAlert(start: every(30.min)) {
    let line = (`df -P /`.out or { "" }).lines().last() ?? ""
    let parts = line.split()
    let used = parts.len() > 4 ? parts[4].trim_end("%").to_int() ?? 0 : 0
    if used >= 90 {
        `notify-send "Disk almost full" "{used}% of / is used"` or { print("disk at {used}%") }
    }
}
```

### Stop a stuck program

```rbis
let name = sys.args.first() ?? "steamwebhelper"
let stuck = sys.processes().filter(p => p.name == name)
if stuck.len() == 0 { print("no {name} running") }
for p in stuck {
    print("stopping {p.name} ({p.pid}), using {p.memory_mb ?? "?"} MB")
    p.kill()                 // asks politely; kill(force: true) if it won't go
}
```

### Count pending updates

```rbis
// pacman-contrib's checkupdates doesn't touch the real database, so it's safe to run any time.
if !sh.has("checkupdates") {
    print("checkupdates comes with pacman-contrib: sudo pacman -S pacman-contrib")
} else {
    let r = `checkupdates`                 // exit code 2 means nothing to update
    let count = r.out.lines().filter(l => l != "").len()
    print(count == 0 ? "up to date ✿" : "{count} update(s) waiting")
}
```

### Make sure tools are installed

```rbis
// The block runs once ffmpeg and jq are there (installing them after asking if they aren't).
with env(packages: ["ffmpeg", "jq"]) {
    $ ffmpeg -hide_banner -version
    $ jq --version
}
```

## Text and data

### Read a log with a grammar

```rbis
// PEG grammars instead of regexes: named captures, readable rules.
let line = peg {
    time: capture(digits + ":" + digits + ":" + digits),
    space,
    level: "[" + capture(word) + "]",
    space,
    message: capture(rest)
}
let log = """
    12:01:07 [info] sddm: greeter started
    12:01:09 [warn] pipewire: no default sink yet
    12:02:44 [error] steam: runtime update failed
    """
for l in log.lines() {
    let m = line.match(l)
    if m != nil and m.level == "error" { print("{m.time}  {m.message}") }
}
```

### CSV to JSON

```rbis
// A simple CSV (no quoted commas) with a header row → a JSON list of objects.
let text = "name,age,city\nMaddie,27,Glasgow\nRue,34,Edinburgh"
let rows = text.lines()
let header = rows[0].split(",")
var records = []
for r in rows[1:] {
    var record = {}
    for i, v in r.split(",") { record[header[i]] = v }
    records.push(record)
}
print(json.stringify(records, pretty: true))
```

### Report from JSON with a query

```rbis
let worlds = json.parse("""
    [{"name": "Harborlight Loft", "visits": 1520, "tags": ["cozy"]},
     {"name": "Rainy Tower", "visits": 860, "tags": ["cozy", "city"]},
     {"name": "Test World", "visits": 12, "tags": []}]
    """)
let popular = select w.name, w.visits from w in worlds where w.visits > 100 order by w.visits desc
for r in popular { print(r.name.pad_right(20), r.visits) }
print("total visits:", worlds.map(w => w.visits).sum())
```

### Count words

```rbis
let text = "build loads make loads build more"
let counts = text.split().group_by(w => w)
for word, list in counts { print(word, list.len()) }
```

## Web

### Call a JSON API

```rbis
let res = http.get("https://api.github.com/repos/Edx-X11/RBIScript/releases/latest",
                   headers: {Accept: "application/vnd.github+json"})
if res.ok {
    let release = res.json()
    print("latest: {release.tag_name}")
    for a in release.assets { print("  {a.name} ({(a.size / 1024).round()} KB)") }
} else {
    print("GitHub said {res.status}")
}
```

### Download a file

```rbis
let url = "https://github.com/Edx-X11/RBIScript/releases/latest/download/rbis.jar"
let to = fs.home() / "Downloads" / "rbis.jar"
http.download(url, to)          // into a .part file, renamed when complete
print("saved {to} ({fs.size(to)} bytes)")
```

### Post to a Discord webhook

```rbis
// Keep the webhook URL out of the script: put it in an environment variable.
let hook = env.get("DISCORD_WEBHOOK") ?? ""
if hook == "" {
    print("set DISCORD_WEBHOOK first")
} else {
    http.post(hook, json: {content: "Build finished on {sys.hostname()} ✿"}, check: true)
}
```

### Wait for the network

```rbis
// Useful at login, before anything that downloads.
if net.wait_for_link(timeout: 60.sec) {
    print("online")
} else {
    print("still offline after a minute")
}
```

## VRChat and Steam

### Find your VRChat logs

```rbis
// VRChat writes output_log_*.txt files; under Proton they're inside Steam's compatdata folder.
let candidates = [
    fs.home() / ".local/share/Steam/steamapps/compatdata/438100/pfx/drive_c/users/steamuser/AppData/LocalLow/VRChat/VRChat",
    fs.home() / "AppData/LocalLow/VRChat/VRChat",
]
let folder = candidates.find(f => fs.exists(f))
if folder == nil {
    print("no VRChat log folder found")
} else {
    let newest = select f from f in fs.glob(folder / "output_log_*.txt") order by f.name desc limit 1
    if newest.len() > 0 {
        let joins = fs.read_lines(newest[0]).filter(l => l.contains("Joining wrld_"))
        print("{joins.len()} world joins in {newest[0].name}")
        for l in joins.take(5) { print("  " + l.split("Joining ").last()) }
    }
}
```

### Is a VR headset plugged in?

```rbis
let headsets = hw.vr()
if headsets.len() == 0 {
    print("no headset found")
} else {
    for h in headsets { print("found {h.name}") }
}
// or react when one is plugged in:
events.on(:headset_connected) { |h| print("hello, {h?.name ?? "headset"}") }
```

### Back up a Unity world project

```rbis
// Packs Assets, Packages and ProjectSettings (not the Library cache) into a .rbicrate.
import rbi.crate

let project = p"{sys.args.first() ?? "."}"
if !fs.exists(project / "Assets") { throw ValueError("{project} doesn't look like a Unity project") }
let staging = fs.temp(dir: true)
for part in ["Assets", "Packages", "ProjectSettings"] {
    if fs.exists(project / part) { fs.copy(project / part, staging / part) }
}
let out = fs.home() / "Backups" / "{project.name}-{time.today()}.rbicrate"
fs.mkdir(out.parent)
crate.pack(staging, out, name: project.name, kind: "vrc-bundle", tags: ["vrchat", "unity"])
fs.delete(staging, recursive: true)
print("✓ {out.name}")
```

## Running things

### Do several things at once

```rbis
// Check several hosts at the same time instead of one after another.
let hosts = ["etworks.xyz", "github.com", "archlinux.org"]
let tasks = hosts.map(h => spawn { `ping -c 1 -W 2 {h}`.ok })
let results = await tasks
for i, h in hosts { print(results[i] ? "✓" : "✗", h) }
```

### Retry with a wait

```rbis
fn retry(times: Int, f) {
    var wait = 1.sec
    for attempt in 1..times {
        try {
            return f()
        } catch (e) {
            if attempt == times { throw e }
            print("attempt {attempt} failed ({e.message}); trying again in {wait}")
            sleep(wait)
            wait = wait * 2
        }
    }
}

let n = retry(3, () => 42)
print(n)
```

### Run every morning

```rbis
// rbis service install morning.rbis  →  a systemd timer, a Windows scheduled task or a macOS LaunchAgent
import rbi.weather

service Morning(start: at("07:30")) {
    let w = weather.now("Glasgow")
    let summary = "{w.desc}, {w.temp_c}°C (high {w.high_c}°C)"
    `notify-send "Good morning" "{summary}"` or { print(summary) }
}
```

### Remember a value between runs

```rbis
// @persist keeps a var's value in ~/.rbis/state between runs.
@persist var runs = 0
runs += 1
print("this script has run {runs} time(s)")
```

## Talking to people

### A menu

```rbis
let choice = term.choose("What should I do?", ["Update the system", "Clean the cache", "Nothing"])
print("you picked: {choice}")
```

### Ask before anything risky

```rbis
if term.confirm("Delete the build folder?", default: false) {
    fs.delete(p"build", recursive: true)
    print("deleted")
}
// RBIS_YES=1 answers yes to every question, for unattended runs
```

### A progress bar

```rbis
let bar = term.progress(40, label: "copying")
for i in 1..40 {
    sleep(20.ms)
    bar.tick()
}
bar.done()
```

### A small window

```rbis
view Counter {
    state count = 0
    body {
        VStack {
            Text("Sheep counted: {count}").bold()
            Button("Add one") { count += 1 }
        }
    }
}
let c = Counter()
print(c.snapshot("counter.png"))     // a picture, no screen needed; c.show() opens a real window
```

## Safety

### Run a plugin with limits

```rbis
// Whatever the plugin does, it can only read its own folder and run git.
let plugin_dir = p"plugins/changelog"
with caps(read: [plugin_dir, p"."], run: ["git"]) {
    let log = `git log --oneline -5`
    print(log.ok ? log.out : "not a git repository")
}
```

From outside a script, the same for a whole file: `rbis --allow-read=. --allow-run=git plugin.rbis`.

### A config file as a little language

```rbis
dialect Setup {
    var plan = []
    need (programs: Word...) => plan.push("install " + programs.map(p => p.name).join(", "))
    warn disk at (percent: Int) => plan.push("warn when the disk is {percent}% full")
    every (n: Int) (unit: Word) run (task: String) => plan.push("run {task} every {n} {unit.name}")
    on end => plan
}

let plan = Setup #[
    need git curl ffmpeg
    warn disk at 85
    every 2 hours run "backup"
]
for step in plan { print("•", step) }
```
