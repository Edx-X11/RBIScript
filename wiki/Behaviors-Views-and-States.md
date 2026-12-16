# Behaviors, views and states

RBIScript borrows three ideas from game and app engines: Udon-style **behaviors** for VRChat world logic,
SwiftUI-style **views**, and WitcherScript-style **states**.

## Behaviors (VRChat / Udon)

```rbis
behavior DoorController {
    @synced(smooth)
    var is_open: Bool = false on_change(open) {
        animate_door(open)
    }

    fn animate_door(bool open) => print(open ? "opening" : "closing")

    on interact(player: Player) {
        take_ownership(self) unless is_owner(self)
        is_open = !is_open
        sync(self)                       // RequestSerialization()
    }
}

behavior BombTimer {
    fn arm() {
        after 5.0.sec => self.explode()
        after 10.frames => self.flash_light()
    }

    @networked(target: :all)
    fn explode() { play_sound(:boom) }
}
```

- `on start` runs when the behavior is made; `on <event>(...)` handles anything else (`interact`, `pickup`,
  `player_joined`...).
- `on_change(new_value) { }` runs whenever a field (or a top-level `var`) gets a different value.
- `@synced`, `@expose` and `@networked(target: :all)` mark what the Udon version will sync, show in the inspector and
  send over the network.
- `after 5.sec => ...` and `after 10.frames => ...` delay code without blocking.

### The local simulator

`rbis` can't talk to VRChat, so behaviors run in a small **single-player simulator** where you are always the
owner. That's enough to sketch and test logic away from Unity:

```rbis
let door = DoorController()                         // runs `on start`
door.emit(:interact, Player { name: "RedBaa" })     // fire an event
print(door.is_open, door.syncs)                     // true 1
let mirror = MirrorToggle(mirror_obj: { active: false })   // fill @expose fields by name, like the inspector
```

`sync(obj)` counts syncs (`obj.syncs`), `take_ownership`/`release_ownership`/`is_owner` track ownership, and
`@networked` methods run locally. Compiling behaviors to UdonSharp for real worlds is on the [[Roadmap and Contributing|roadmap]].

## Views (SwiftUI-style)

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

Pieces: `VStack`, `HStack`, `ZStack`, `Group`, `Section`, `Text`, `Label`, `Button`, `Toggle`, `ProgressBar`,
`Image`, `Spacer` and `Divider`. Modifiers: `.color(:red)` (any E_DX Rose name or `"#hex"`), `.bold()`,
`.padding()` and friends. In `rbis`, views are drawn as text, which makes them easy to test (`press` returns
the new drawing). A graphical renderer for RBI OS apps is on the roadmap.

## States (WitcherScript-style)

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
