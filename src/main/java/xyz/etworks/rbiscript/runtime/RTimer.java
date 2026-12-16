package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.ScheduledFuture;

/** What {@code after d => action} gives back: {@code .cancel()} stops it if it hasn't run yet. */
public final class RTimer {
    public volatile ScheduledFuture<?> future;
    public final long millis;
    /** Set once: by the timer when it starts running, or by cancel() if that comes first. */
    private final java.util.concurrent.atomic.AtomicBoolean claimed = new java.util.concurrent.atomic.AtomicBoolean();
    /** What to do when a cancel wins (the program stops waiting for this timer). */
    Runnable onCancel = () -> { };

    public RTimer(long millis) {
        this.millis = millis;
    }

    /** True for whoever gets here first: the timer starting, or cancel(). */
    boolean claim() {
        return claimed.compareAndSet(false, true);
    }

    /** Stops the timer if it hasn't started running yet. */
    public boolean cancel() {
        if (!claim()) return false;
        if (future != null) future.cancel(false);
        onCancel.run();
        return true;
    }

    @Override
    public String toString() {
        return "<timer " + millis + " ms" + (future != null && future.isDone() ? " done" : "") + ">";
    }
}
