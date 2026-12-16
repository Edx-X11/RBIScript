# Behaviors, scripts, supervisors, views and states

RBIScript borrows ideas from game engines and long-running systems, for ordinary programs: **behaviors** take
ideas from VRChat's Udon, **scripts** from Bethesda's Papyrus, **supervisors** from Erlang, **views** from SwiftUI,
**states** from WitcherScript, **grains** from Microsoft Orleans and **saved state** from Smalltalk. None of them need those engines; they're just good ways to write event-driven
code.

## Behaviors (ideas from Udon)

A `behavior` is a class built around events. Udon taught three useful habits: send events **by name**, publish
changes to shared state **together**, and say **who owns** an object.

```rbis
behavior Door {
    @synced var is_open: Bool = false on_change(open) {
        print(open ? "opening" : "closing")
    }
    @synced var opened_by = ""

    on use(String who) {
        take_ownership(self) unless is_owner(self)
        is_open = !is_open
        opened_by = who
        sync(self)
    }

    @networked fn ring() => print("ding")
}

let door = Door()                                   // runs `on start`, if there is one
door.observe { |changes| print("changed: {changes}") }
door.emit(:use, "RedBaa")                           // changed: {is_open: true, opened_by: "RedBaa"}
door.emit(:ring)                                    // @networked methods can be sent by name too
```

- **Events.** `on name(...) { }` handles an event; `obj.emit(:name, args)` (or `emit(obj, :name, ...)`) sends one.
  A method marked `@networked` or `@event` can also be reached by name, like Udon's SendCustomEvent. An event
  nobody handles does nothing.
- **`on_change(value) { }`** runs whenever a field (or a top-level `var`) gets a different value.
- **`@synced` and `sync()`.** Changes to `@synced` fields are collected; `sync(obj)` hands them, as one table, to
  everything that called `obj.observe(fn)`, and returns them. `obj.pending_changes` shows what's waiting.
  `observe` returns a function that stops observing.
- **Ownership.** Whoever makes an object owns it. In programs with `spawn`, `take_ownership(obj)` makes the
  current task the owner, `is_owner(obj)` asks, and `release_ownership(obj)` lets go. It's a convention, not a
  lock: use it to agree which task changes what.
- **`after 5.sec => ...`** and `after 10.frames => ...` (60 frames a second) delay code without blocking.
- **`@expose`** fields can be filled by name when the object is made: `Mirror(target: lamp)`.

## Scripts (ideas from Papyrus)

A `script` starts by itself where it's written, then sleeps until a timer or an event wakes it. While it's waiting
for system events, the program keeps running (Ctrl+C stops it).

```rbis
script BatteryWatcher {
    @prop var every = 60.sec

    on init {
        self.register_timer(every)
        self.register_event(:power_cable_unplugged, :battery_low)
    }

    on timer {
        check_battery_health()
        self.register_timer(every)                  // schedule the next check
    }

    on event(:power_cable_unplugged) {
        $ powerprofilesctl set power-saver
    }

    on event(:battery_low, int pct) => print("battery at {pct}%")
}
```

- `on init` runs when the script starts. `BatteryWatcher.instance` is the running script.
- `self.register_timer(delay)` fires `on timer` once after the delay (register again to repeat);
  `self.cancel_timer()` stops it.
- `self.register_event(:a, :b)` subscribes to named events and `self.unregister_event(:a)` stops;
  `on event(:name, args) { }` handles them. A short handler can be `=> expression`.
- `@prop` marks a setting, like a Papyrus property.

**Events.** Anything can send an event: `events.send(:deploy_done, version)` delivers it straight away and says how
many handlers got it. `events.on(:name) { |data| ... }` listens without a script, and
`events.wait(:name, timeout: 30.sec)` waits for the next one. These come from the system by themselves, checked
while someone listens (power, battery and network every two seconds):

| Event | When |
| --- | --- |
| `:power_cable_unplugged`, `:power_cable_plugged` | Mains power changes (Linux, from `/sys/class/power_supply`) |
| `:battery_low` | The battery drops below 15% (Linux); passes the percentage |
| `:network_down`, `:network_up` | Every network link but loopback goes down, or one comes back |
| `:usb_added`, `:usb_removed` | A USB device is plugged in or taken out (Linux and Windows); passes `{name, vendor_id, product_id, usb_id}` |
| `:headset_connected`, `:headset_disconnected` | A VR headset (VIVE, Index, Quest, Pimax, Bigscreen) appears or goes; passes the device with its `vendor` |
| `:disk_low` | Free space on the disk with your home folder drops below 10% (checked every 30 s); passes the percentage free |

```rbis
events.on(:headset_connected) { |h| print("{h.vendor} headset plugged in: {h.name}"); $ steam steam://rungameid/438100 }
```

`net.wait_for_link(timeout: 10.sec)` waits for a network link the same way (true or false), and `net.online()`,
`net.local_ip()` and `net.interfaces()` describe the links.

## Supervisors (ideas from Erlang)

A supervisor looks after tasks and starts them again when they fail:

```rbis
supervisor HealthDaemon(strategy: :one_for_one, max_restarts: 5, within: 60.sec) {
    spawn sensor_reader()
    spawn cloud_sync_worker()
}

supervisor Stream(strategy: :rest_for_one) {   // each task needs the ones before it
    spawn connect_to_server()
    spawn read_messages()
    spawn update_board()
}

HealthDaemon.wait()          // or let it run; the program waits for it anyway
```

- A failed task is reported and started again, waiting a little longer each time (0.2 s, 0.4 s ... up to 5 s).
- More than `max_restarts` restarts within `within` (60 seconds unless you say) and the supervisor gives up,
  stops its other tasks and reports it.
- A task that finishes normally stays finished, unless `restart: :always`.
- The strategy says which tasks start again when one fails:

  | Strategy | Starts again | Use it when |
  | --- | --- | --- |
  | `:one_for_one` (the default) | just the task that failed | the tasks don't depend on each other |
  | `:one_for_all` | every task that's still running, and the failed one | they all share something, like a connection |
  | `:rest_for_one` | the failed task and the tasks listed after it | later tasks depend on earlier ones |

  Tasks being restarted are stopped first: they stop at their next loop round, function call or wait.
- The handle has `.status` (`:running`, `:finished`, `:stopped` or `:failed`), `.strategy`, `.restarts()`,
  `.running()` (tasks running now), `.stop()` and `.wait()` (or `.wait(timeout: 5.sec)`).

## Views (ideas from SwiftUI)

```rbis
view HeartRateMonitor {
    @state var bpm: Int<bpm> = 72
    @state var steps: Int<steps> = 4_250

    body {
        VStack(spacing: 12) {
            Text("Heart Rate: {bpm}")
                .color(bpm > 120 ? :red : :green)
            Button("Log Workout") {
                steps += 1_000<steps>
            }
        }
    }
}

let monitor = HeartRateMonitor()
monitor.render()                      // draws it in the terminal
monitor.press("Log Workout")          // runs the button, draws it again
```

Pieces: `VStack`, `HStack`, `ZStack`, `Group`, `Section(title: "NOW")`, `Text`, `Label`, `Button`,
`Toggle("Alerts", is_on: alerts) { |on| alerts = on }`, `ProgressBar(value, total: 100)`, `Image("photo.png")`,
`Spacer` and `Divider`. Modifiers: `.color(:red)` (any E_DX Rose name or `"#hex"`), `.background(:night)`,
`.font(:title)` (`:large_title :title :title2 :headline :subheadline :body :caption :mono`, or a size),
`.bold()`, `.italic()`, `.dim()`, `.padding(12)`, `.width(200)`, `.align(:center)`. Stacks take `spacing:` and
`alignment:`.

### In a window

```rbis
let monitor = HeartRateMonitor()
monitor.show(title: "Heart Rate", width: 440)       // a real window, in E_DX Rose
monitor.snapshot("monitor.png", width: 440, scale: 2, theme: :light)   // a picture; no screen needed
```

`show()` opens the view in a window of its own: buttons and toggles work, it redraws by itself when its `@state`
changes, and the program keeps running until the window is closed (or `.close()` on what `show()` returns).
`theme: :light` gives the light look. `snapshot()` draws the same thing to a PNG, which works anywhere, including
servers and tests, and `layout(width: 440)` says where each piece lands (for tests that check the arrangement).

Views also draw as text in the terminal: `render()` prints the view, and `press("Label")` runs a button or flips a
toggle, then gives the new drawing. That makes them easy to test.

## States (ideas from WitcherScript)

A class can have states. While one is active, its methods and events replace the class's own, and switching runs
`on exit` and `on enter`:

```rbis
class HealthTracker {
    var bpm: Int = 70
    fn on_tick() => log_passive(bpm)

    state Workout {
        on enter { sensor.set_rate(100<hz>) }
        fn on_tick() => stream_live_metrics(bpm)
        on exit  { save_workout_summary() }
    }
}

tracker.goto_state(:Workout)    // runs `on enter`
tracker.on_tick()               // the Workout version
tracker.state                   // :Workout
tracker.goto_state(null)        // runs `on exit`, back to the class's own methods
```

## Values that last (ideas from Smalltalk)

`@persist` keeps a variable's value between runs. It takes its saved value when the script starts, and it's saved
whenever it changes (and when the script ends, so changes inside lists and tables are kept too):

```rbis
@persist var runs = 0
@persist var seen: List<String> = []
runs += 1
seen.push(time.today())
print("This is run {runs}.")
```

Each script has its own file in `~/.rbis/state` (set `RBIS_STATE_DIR` to move them). `@persist(file: "shared.json")`
uses a file of your choosing, which several scripts can share. Values are kept as JSON; structs come back as
structs and decimals stay exact when the variable says its type. If a saved value no longer fits (the type
changed), rbis says so and the variable starts from its first value.

`sys.state` looks after them: `path()`, `save()`, `forget("name")`, `clear()`, and snapshots of every `var` in the
script: `let snap = sys.state.snapshot()` saves them, `sys.state.restore(snap)` puts them back.

## Grains (ideas from Orleans)

A grain is an object you get by id. There's one per id, made the first time it's asked for, and it handles **one call
at a time**: a second caller waits until the first call has finished, even while that call sleeps, downloads or runs
a command. So its fields never change halfway through a call, which a plain class can't promise once tasks are
involved.

```rbis
@persist
grain Wallet {
    var coins: Int = 0
    fn add(n: Int) {
        let before = coins
        sleep(5.ms)                  // another task's add() waits here instead of clashing
        coins = before + n
    }
    fn balance() => coins
}

Wallet.get("maddie").add(5)          // the same Wallet every time for "maddie"
Wallet.get("kyota").balance()        // a different one
Wallet.ids()                         // ["kyota", "maddie"]
```

Inside a grain, `id` is its id. With `@persist` (or `@persist(dir: ...)`), each grain's fields are saved after every
call and loaded the next time it's asked for, so a grain picks up where it left off, even after a restart.
`Wallet.forget("kyota")` removes one. Calling `Wallet()` directly is an error: grains come from `get`. Two grains
calling each other at the same moment would wait for each other, so rbis gives up after a minute and says so.

## Rules (ideas from Inform 7)

A rule runs its block whenever its condition **turns** true:

```rbis
class Player { var hp = 100 }
let player = Player()
var theme = :light
var hour = 12

rule "low health" when player.hp < 20 {
    print("Find a potion!")
}

rule "night mode" when hour >= 21 or hour < 7 {
    theme = :dark
}

player.hp = 12                       // prints "Find a potion!"
hour = 22                            // theme is now :dark
```

rbis looks at a rule again each time a variable or field its condition reads is changed (`player`, `.hp` above), so
nothing polls. A rule whose condition is already true when it's declared runs straight away. It runs once when the
condition becomes true, and not again until the condition has been false in between, so a rule that changes what it
reads (`rule "cap" when level > 3 { level = 3 }`) doesn't loop. Declaring a rule with a name that's already used
replaces the old one.

The `rules` module looks after them: `rules.list()` (each one's `name`, `on`, `fired` count and what it `reads`),
`rules.off(name)`, `rules.on(name)` (which looks again straight away), `rules.fired(name)`, and `rules.check()` to
look at every rule after a change rbis can't see, like an item pushed onto a list. A condition that reads nothing
that can change (`rule "x" when true`) is a syntax error.

