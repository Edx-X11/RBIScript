package xyz.etworks.rbiscript.runtime;

import java.util.Map;

/**
 * A number with a unit: {@code 72<bpm>}, {@code 5.sec}. Adding or comparing needs the same unit; time units convert
 * between each other (ms, sec, min, hr, frames at 60 per second).
 */
public record Quantity(double value, String unit, boolean whole) {

    /** Seconds in one of each time unit. */
    static final Map<String, Double> TIME = Map.of(
            "ms", 0.001, "sec", 1.0, "s", 1.0, "min", 60.0, "hr", 3600.0, "h", 3600.0, "frames", 1.0 / 60, "frame", 1.0 / 60,
            "day", 86400.0, "days", 86400.0);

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
        if (isTime() && TIME.containsKey(other)) {
            double v = seconds() / TIME.get(other);
            return new Quantity(v, other, false);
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
