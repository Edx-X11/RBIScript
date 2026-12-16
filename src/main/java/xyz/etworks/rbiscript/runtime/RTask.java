package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** A spawned task. {@code await task} waits for its value (or its error). */
public final class RTask {
    public final CompletableFuture<Object> future = new CompletableFuture<>();
    public final String label;
    public volatile boolean awaited;

    public RTask(String label) {
        this.label = label;
    }

    public Object await() {
        return Gil.blocking(() -> {
            try {
                return future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Interrupted while waiting for a task.");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RbisException re) throw re;
                throw RbisException.of("Error", String.valueOf(e.getCause()));
            }
        });
    }

    public boolean done() {
        return future.isDone();
    }

    @Override
    public String toString() {
        return "<task " + label + (done() ? " done" : " running") + ">";
    }
}
