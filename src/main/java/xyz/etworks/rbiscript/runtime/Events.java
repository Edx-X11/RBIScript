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

    /**
     * Events the system sends by itself. Power and battery read Linux's /sys; network and disk work everywhere;
     * USB and headset events work on Linux and Windows.
     */
    public static final List<String> SYSTEM = List.of(
            "power_cable_plugged", "power_cable_unplugged", "battery_low", "network_up", "network_down",
            "usb_added", "usb_removed", "headset_connected", "headset_disconnected", "disk_low");
    private static final List<String> USB_EVENTS = List.of("usb_added", "usb_removed", "headset_connected", "headset_disconnected");
    /** disk_low fires when free space on the disk holding the home folder drops below this share. */
    static final double DISK_LOW = 0.10;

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

    private boolean wanted(List<String> names) {
        for (String n : names) {
            if (!subscribers.getOrDefault(n, Set.of()).isEmpty() || !listeners.getOrDefault(n, List.of()).isEmpty()) return true;
        }
        return false;
    }

    private synchronized void startPoller() {
        if (poller != null) return;
        poller = Thread.ofPlatform().daemon().name("rbis-system-events").start(() -> {
            Boolean ac = acOnline();
            Long battery = batteryPercent();
            boolean net = networkUp();
            List<Devices.Usb> usb = null;
            Double free = diskFree();
            long round = 0;
            while (true) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
                round++;
                Boolean ac2 = acOnline();
                if (ac != null && ac2 != null && !ac.equals(ac2)) fire(ac2 ? "power_cable_plugged" : "power_cable_unplugged");
                ac = ac2;
                Long b2 = batteryPercent();
                if (battery != null && b2 != null && battery >= 15 && b2 < 15) fire("battery_low", b2);
                battery = b2;
                boolean net2 = networkUp();
                if (net != net2) fire(net2 ? "network_up" : "network_down");
                net = net2;
                // USB: every 2 s on Linux (it's a folder read), every 6 s on Windows (it asks PowerShell)
                if (wanted(USB_EVENTS) && (!Shell.WINDOWS || round % 3 == 0)) {
                    List<Devices.Usb> usb2 = Devices.usb();
                    if (usb != null && usb2 != null) usbChanges(usb, usb2);
                    if (usb2 != null) usb = usb2;
                } else if (!wanted(USB_EVENTS)) {
                    usb = null; // start fresh when someone listens again
                }
                if (round % 15 == 0) { // disk space every 30 s
                    Double free2 = diskFree();
                    if (free != null && free2 != null && free >= DISK_LOW && free2 < DISK_LOW) {
                        fire("disk_low", Math.round(free2 * 1000) / 10.0);
                    }
                    free = free2;
                }
            }
        });
    }

    /** Fires usb_added / usb_removed for each change, and headset_* when a VR headset is among them. */
    private void usbChanges(List<Devices.Usb> before, List<Devices.Usb> after) {
        for (Devices.Usb d : after) if (!before.contains(d)) fire("usb_added", d.toTable());
        for (Devices.Usb d : before) if (!after.contains(d)) fire("usb_removed", d.toTable());
        List<Devices.Usb> h1 = Devices.headsets(before), h2 = Devices.headsets(after);
        for (Devices.Usb d : h2) {
            if (h1.stream().noneMatch(o -> o.id().equals(d.id()))) fire("headset_connected", headset(d));
        }
        for (Devices.Usb d : h1) {
            if (h2.stream().noneMatch(o -> o.id().equals(d.id()))) fire("headset_disconnected", headset(d));
        }
    }

    private static RTable headset(Devices.Usb d) {
        RTable t = d.toTable();
        t.put("vendor", Devices.maker(d));
        return t;
    }

    /** The share of the home folder's disk that's free (0 to 1), or null. */
    static Double diskFree() {
        java.io.File home = new java.io.File(System.getProperty("user.home", "/"));
        long total = home.getTotalSpace();
        return total <= 0 ? null : (double) home.getUsableSpace() / total;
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
