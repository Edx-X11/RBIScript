package xyz.etworks.rbiscript.runtime;

import java.util.Iterator;
import java.util.NoSuchElementException;

/** {@code 0..10} (both ends included) or {@code 0..<10} (end left out), with an optional step. */
public record RRange(long from, long to, boolean inclusive, long step) implements Iterable<Object> {

    public long last() {
        return inclusive ? to : (step > 0 ? to - 1 : to + 1);
    }

    public boolean contains(long v) {
        if (step > 0 ? (v < from || v > last()) : (v > from || v < last())) return false;
        return (v - from) % step == 0;
    }

    public long size() {
        long span = step > 0 ? last() - from : from - last();
        return span < 0 ? 0 : span / Math.abs(step) + 1;
    }

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            long cur = from;

            @Override
            public boolean hasNext() {
                return step > 0 ? cur <= last() : cur >= last();
            }

            @Override
            public Object next() {
                if (!hasNext()) throw new NoSuchElementException();
                long v = cur;
                cur += step;
                return v;
            }
        };
    }

    @Override
    public String toString() {
        return from + (inclusive ? ".." : "..<") + to + (step != 1 ? " step " + step : "");
    }
}
