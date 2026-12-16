package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.ScheduledFuture;

/** What {@code after d => action} gives back: {@code .cancel()} stops it if it hasn't run yet. */
public final class RTimer {
    public volatile ScheduledFuture<?> future;
    public final long millis;

    public RTimer(long millis) {
        this.millis = millis;
    }

    public boolean cancel() {
        return future != null && future.cancel(false);
    }

    @Override
    public String toString() {
        return "<timer " + millis + " ms" + (future != null && future.isDone() ? " done" : "") + ">";
    }
}
