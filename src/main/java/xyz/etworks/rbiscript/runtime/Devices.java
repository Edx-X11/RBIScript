package xyz.etworks.rbiscript.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * USB devices and VR headsets. Linux reads /sys/bus/usb/devices (no lsusb needed); Windows asks PowerShell for
 * plugged-in USB devices; other systems report nothing yet (null from {@link #usb()}).
 */
public final class Devices {

    private Devices() {
    }

    /** One USB device: ids as four lowercase hex digits, and the best name the system gives. */
    public record Usb(String vendorId, String productId, String name) {
        public String id() {
            return vendorId + ":" + productId;
        }

        public RTable toTable() {
            RTable t = new RTable();
            t.put("name", name);
            t.put("vendor_id", vendorId);
            t.put("product_id", productId);
            t.put("usb_id", id());
            return t;
        }
    }

    /** Headset makers by USB vendor id. */
    private static final Map<String, String> VR_VENDORS = Map.of(
            "28de", "Valve", "2833", "Meta (Oculus)", "35bd", "Bigscreen", "0bb4", "HTC", "0483", "Pimax");
    /**
     * These makers also make phones, controllers and dongles, and Windows lists a headset's parts under names like
     * "USB Input Device", so a device only counts when its name looks like a headset.
     */
    private static final Pattern HEADSET_NAME = Pattern.compile(
            "(?i)vive|index hmd|\\bhmd\\b|headset|pimax|crystal|beyond|\\bvr\\b|rift|quest|oculus|bigscreen");
    /** Parts that aren't the headset itself: controllers, dongles, the Lighthouse chip inside a headset. */
    private static final Pattern NOT_HEADSET = Pattern.compile(
            "(?i)controller|watchman|dongle|steam deck|receiver|keyboard|mouse|fpga|audio|camera|bluetooth|hub");

    private static final Pattern WIN_ID = Pattern.compile("(?i)USB\\\\VID_([0-9A-F]{4})&PID_([0-9A-F]{4})");

    /** The USB devices plugged in now, or null when this system can't say. */
    public static List<Usb> usb() {
        if (Shell.WINDOWS) return windowsUsb();
        Path root = Path.of("/sys/bus/usb/devices");
        if (!Files.isDirectory(root)) return null;
        List<Usb> out = new ArrayList<>();
        try (var s = Files.list(root)) {
            for (Path d : s.sorted().toList()) {
                String vid = read(d.resolve("idVendor"));
                String pid = read(d.resolve("idProduct"));
                if (vid == null || pid == null) continue; // an interface, not a device
                String product = read(d.resolve("product"));
                String maker = read(d.resolve("manufacturer"));
                if (product != null && product.toLowerCase(Locale.ROOT).contains("host controller")) continue; // root hubs
                String name = product != null ? (maker != null && !product.startsWith(maker) ? maker + " " + product : product)
                        : maker != null ? maker : "USB device " + vid + ":" + pid;
                out.add(new Usb(vid.toLowerCase(Locale.ROOT), pid.toLowerCase(Locale.ROOT), name));
            }
        } catch (IOException e) {
            return null;
        }
        return out;
    }

    private static List<Usb> windowsUsb() {
        String ps = "[Console]::OutputEncoding = [Text.Encoding]::UTF8; Get-CimInstance Win32_PnPEntity -Filter \"PNPDeviceID LIKE 'USB\\\\VID_%'\" | "
                + "ForEach-Object { $_.PNPDeviceID + '|' + $_.Name }";
        String text;
        try {
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", ps)
                    .redirectErrorStream(true).start();
            p.getOutputStream().close();
            text = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (p.waitFor() != 0) return null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        List<Usb> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String line : text.split("\\R")) {
            var m = WIN_ID.matcher(line);
            if (!m.find()) continue;
            String vid = m.group(1).toLowerCase(Locale.ROOT), pid = m.group(2).toLowerCase(Locale.ROOT);
            int bar = line.indexOf('|');
            String name = bar >= 0 ? line.substring(bar + 1).strip() : "";
            if (name.isEmpty()) name = "USB device " + vid + ":" + pid;
            if (seen.add(vid + ":" + pid + ":" + name)) out.add(new Usb(vid, pid, name));
        }
        return out;
    }

    /** The VR headsets among {@code devices} (one entry per headset maker and product). */
    public static List<Usb> headsets(List<Usb> devices) {
        List<Usb> out = new ArrayList<>();
        if (devices == null) return out;
        for (Usb d : devices) {
            if (!VR_VENDORS.containsKey(d.vendorId())) continue;
            if (NOT_HEADSET.matcher(d.name()).find() || !HEADSET_NAME.matcher(d.name()).find()) continue;
            if (out.stream().noneMatch(o -> o.id().equals(d.id()))) out.add(d);
        }
        return out;
    }

    public static String maker(Usb headset) {
        return VR_VENDORS.getOrDefault(headset.vendorId(), "Unknown");
    }

    private static String read(Path p) {
        try {
            return Files.exists(p) ? Files.readString(p).strip() : null;
        } catch (IOException e) {
            return null;
        }
    }
}
