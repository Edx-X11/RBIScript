package xyz.etworks.rbiscript.runtime;

import java.io.IOException;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Named events, Papyrus-style: scripts register_event(:name) and handle it in {@code on event(:name) { }};
 * anything can listen with events.on(:name) and send with events.send(:name, data). A few events come from the
 * system itself (power cable, battery, network), checked every two seconds while someone is listening for them.
 */
public final class Events {

    /** Events the system sends by itself (Linux reads /sys; the network ones work everywhere). */
    public static final List<String> SYSTEM = List.of(
            "power_cable_plugged", "power_cable_unplugged", "battery_low", "network_up", "network_down");

    private final Interpreter in;
    private final Map<String, Set<RObject>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, List<RCallable>> listeners = new ConcurrentHashMap<>();
    private volatile Thread poller;

    Events(Interpreter in) {
        this.in = in;
    }

    public void subscribe(RObject o, String name) {
        boolean added = subscribers.computeIfAbsent(name, k -> ConcurrentHashMap.newKeySet()).add(o);
        if (added && SYSTEM.contains(name)) {
            in.keepAlive.incrementAndGet(); // listening to the system keeps the program running
            startPoller();
        }
    }

    public void unsubscribe(RObject o, String name) {
        Set<RObject> set = subscribers.get(name);
        if (set != null && set.remove(o) && SYSTEM.contains(name)) in.keepAlive.decrementAndGet();
    }

    public NativeFn listen(String name, RCallable fn) {
        listeners.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).add(fn);
        if (SYSTEM.contains(name)) startPoller();
        return new NativeFn("stop", a -> listeners.getOrDefault(name, List.of()).remove(fn));
    }

    /** Delivers an event now (the caller holds the lock): to every subscribed object, then every listener. */
    public long send(String name, List<Object> data) {
        long delivered = 0;
        for (RObject o : subscribers.getOrDefault(name, Set.of())) {
            RFunction h = o.event("event:" + name);
            if (h == null) h = o.event(name);
            if (h == null) continue;
            in.callFunction(h.bind(o), CallArgs.ofList(in, data));
            delivered++;
        }
        for (RCallable fn : listeners.getOrDefault(name, List.of())) {
            fn.call(in, CallArgs.ofList(in, data));
            delivered++;
        }
        return delivered;
    }

    public List<Object> names() {
        Set<String> all = new java.util.TreeSet<>(subscribers.keySet());
        all.addAll(listeners.keySet());
        return new ArrayList<>(all);
    }

    // ============================================================================================== system events

    private synchronized void startPoller() {
        if (poller != null) return;
        poller = Thread.ofPlatform().daemon().name("rbis-system-events").start(() -> {
            Boolean ac = acOnline();
            Long battery = batteryPercent();
            boolean net = networkUp();
            while (true) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
                Boolean ac2 = acOnline();
                if (ac != null && ac2 != null && !ac.equals(ac2)) fire(ac2 ? "power_cable_plugged" : "power_cable_unplugged");
                ac = ac2;
                Long b2 = batteryPercent();
                if (battery != null && b2 != null && battery >= 15 && b2 < 15) fire("battery_low", b2);
                battery = b2;
                boolean net2 = networkUp();
                if (net != net2) fire(net2 ? "network_up" : "network_down");
                net = net2;
            }
        });
    }

    private void fire(String name, Object... data) {
        in.runLater("event :" + name, () -> send(name, new ArrayList<>(List.of(data))));
    }

    /** Whether mains power is connected, from /sys/class/power_supply (null when this machine doesn't say). */
    static Boolean acOnline() {
        Path dir = Path.of("/sys/class/power_supply");
        if (!Files.isDirectory(dir)) return null;
        try (var s = Files.list(dir)) {
            for (Path p : s.toList()) {
                try {
                    String type = Files.readString(p.resolve("type")).strip();
                    if (type.equals("Mains") && Files.exists(p.resolve("online"))) {
                        return Files.readString(p.resolve("online")).strip().equals("1");
                    }
                } catch (IOException ignored) {
                    // not a readable supply
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    static Long batteryPercent() {
        Path dir = Path.of("/sys/class/power_supply");
        if (!Files.isDirectory(dir)) return null;
        try (var s = Files.list(dir)) {
            for (Path p : s.toList()) {
                if (p.getFileName().toString().startsWith("BAT") && Files.exists(p.resolve("capacity"))) {
                    return Long.parseLong(Files.readString(p.resolve("capacity")).strip());
                }
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        return null;
    }

    /** True when an interface other than loopback is up and has an address. */
    public static boolean networkUp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni.isUp() && !ni.isLoopback() && !ni.isVirtual() && ni.getInetAddresses().hasMoreElements()) return true;
            }
        } catch (SocketException e) {
            return false;
        }
        return false;
    }
}
