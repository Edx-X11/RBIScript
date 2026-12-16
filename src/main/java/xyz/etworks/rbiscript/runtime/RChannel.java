package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

/** A Go-style channel: {@code ch <- value} sends, {@code ch.recv()} or {@code for x in ch} receives. */
public final class RChannel {
    private static final Object CLOSED = new Object();
    private static final Object NULL = new Object();
    /** What recv(done, 0) gives when nothing is waiting. */
    public static final Object TIMED_OUT = new Object();
    private final BlockingQueue<Object> queue;
    public final int capacity;
    public final String type;
    private volatile boolean closed;

    public RChannel(int capacity, String type) {
        this.capacity = capacity;
        this.type = type;
        this.queue = capacity <= 0 ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(capacity);
    }

    public void send(Object v) {
        if (closed) throw RbisException.of("ChannelError", "Can't send on a closed channel.");
        Gil.blocking(() -> {
            try {
                queue.put(v == null ? NULL : v);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Interrupted while sending.");
            }
        });
    }

    /** The next value; {@code done[0]} becomes true when the channel is closed and empty. */
    public Object recv(boolean[] done) {
        return recv(done, -1);
    }

    /**
     * The next value, waiting at most {@code timeoutMs} (forever when negative). Throws TimeoutError when nothing
     * arrives in time; {@code timeoutMs == 0} only takes a value that is already waiting.
     */
    public Object recv(boolean[] done, long timeoutMs) {
        long deadline = timeoutMs < 0 ? Long.MAX_VALUE : System.nanoTime() + timeoutMs * 1_000_000L;
        return Gil.blocking(() -> {
            try {
                while (true) {
                    long left = deadline == Long.MAX_VALUE ? 50 : Math.min(50, (deadline - System.nanoTime()) / 1_000_000L);
                    Object v = left <= 0 ? queue.poll() : queue.poll(left, TimeUnit.MILLISECONDS);
                    if (v == CLOSED) {
                        queue.offer(CLOSED); // wake every other receiver too
                        done[0] = true;
                        return null;
                    }
                    if (v != null) return v == NULL ? null : v;
                    if (closed && queue.isEmpty()) {
                        done[0] = true;
                        return null;
                    }
                    if (deadline != Long.MAX_VALUE && System.nanoTime() >= deadline) {
                        if (timeoutMs == 0) return TIMED_OUT;
                        throw RbisException.of("TimeoutError", "Nothing arrived on the channel within " + timeoutMs + " ms.")
                                .error.hint("Add `or { ... }` to do something else when it's quiet.").raise();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                done[0] = true;
                return null;
            }
        });
    }

    public void close() {
        if (closed) return;
        closed = true;
        if (capacity > 0) queue.offer(CLOSED);
    }

    public boolean isClosed() {
        return closed;
    }

    public int size() {
        return queue.size();
    }

    @Override
    public String toString() {
        return "<chan" + (type == null ? "" : "<" + type + ">") + " " + size() + "/" + capacity + (closed ? " closed" : "") + ">";
    }
}
