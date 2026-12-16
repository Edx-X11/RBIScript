package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

/** A Go-style channel: {@code ch <- value} sends, {@code ch.recv()} or {@code for x in ch} receives. */
public final class RChannel {
    private static final Object CLOSED = new Object();
    private static final Object NULL = new Object();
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
        return Gil.blocking(() -> {
            try {
                while (true) {
                    Object v = queue.poll(50, TimeUnit.MILLISECONDS);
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
