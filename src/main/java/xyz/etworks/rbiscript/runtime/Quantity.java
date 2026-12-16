package xyz.etworks.rbiscript.runtime;

import java.util.Map;

/**
 * A number with a unit: {@code 72<bpm>}, {@code 5.sec}. Adding or comparing needs the same unit; time units convert
 * between each other (ms, sec, min, hr, frames at 60 per second).
 */
public record Quantity(double value, String unit, boolean whole) {

    /** Seconds in one of each time unit. */
    static final Map<String, Double> TIME = Map.ofEntries(
            Map.entry("ms", 0.001), Map.entry("sec", 1.0), Map.entry("s", 1.0), Map.entry("min", 60.0),
            Map.entry("hr", 3600.0), Map.entry("h", 3600.0), Map.entry("frames", 1.0 / 60), Map.entry("frame", 1.0 / 60),
            Map.entry("day", 86400.0), Map.entry("days", 86400.0), Map.entry("week", 604800.0), Map.entry("weeks", 604800.0));

    /** Bytes in one of each data size: kb, mb, gb, tb count in 1000s (as disks are sold); kib, mib, gib, tib in 1024s. */
    static final Map<String, Double> DATA = Map.ofEntries(
            Map.entry("b", 1.0), Map.entry("bytes", 1.0), Map.entry("kb", 1e3), Map.entry("mb", 1e6), Map.entry("gb", 1e9),
            Map.entry("tb", 1e12), Map.entry("kib", 1024.0), Map.entry("mib", 1048576.0), Map.entry("gib", 1073741824.0),
            Map.entry("tib", 1099511627776.0));

    /** The family a unit belongs to (time or data), or null for a unit of its own (bpm, px...). */
    static Map<String, Double> family(String unit) {
        if (TIME.containsKey(unit)) return TIME;
        if (DATA.containsKey(unit)) return DATA;
        return null;
    }

    /** Do these two convert into each other (the same unit, or both times, or both data sizes)? */
    public boolean sameKind(Quantity o) {
        return unit.equals(o.unit) || family(unit) != null && family(unit) == family(o.unit);
    }

    /** The value in its family's base unit (seconds or bytes), for comparing. */
    public double base() {
        Map<String, Double> f = family(unit);
        return f == null ? value : value * f.get(unit);
    }

    /** Spelled-out names (1.hour, 30.minutes, 2.seconds) and the unit they mean. */
    static final Map<String, String> ALIASES = Map.of(
            "second", "sec", "seconds", "sec", "secs", "sec", "minute", "min", "minutes", "min", "mins", "min",
            "hour", "hr", "hours", "hr", "hrs", "hr", "millis", "ms");

    public static Quantity of(Object number, String unit) {
        if (number instanceof Long l) return new Quantity(l, unit, true);
        return new Quantity(((Number) number).doubleValue(), unit, false);
    }

    public boolean isTime() {
        return TIME.containsKey(unit);
    }

    public double seconds() {
        Double f = TIME.get(unit);
        if (f == null) throw new RbisException(RError.of("TypeError", "A " + unit + " is not a length of time."));
        return value * f;
    }

    public long millis() {
        return Math.round(seconds() * 1000);
    }

    /** This quantity in another unit of the same kind. */
    public Quantity to(String other) {
        if (other.equals(unit)) return this;
        Map<String, Double> f = family(unit);
        if (f != null && f.containsKey(other)) {
            double v = value * f.get(unit) / f.get(other);
            boolean exact = whole && v == Math.rint(v);
            return new Quantity(v, other, exact);
        }
        throw new RbisException(RError.of("TypeError", "Can't turn " + unit + " into " + other + "."));
    }

    public Object number() {
        if (whole && value == Math.rint(value) && Math.abs(value) < 9e15) return (long) value;
        return value;
    }

    @Override
    public String toString() {
        return Values.str(number()) + " " + unit;
    }
}
