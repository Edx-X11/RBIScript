package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One lock for running RBIScript code, like Python's GIL: spawned tasks, coroutines and {@code after} timers take
 * turns, so scripts never see half-changed lists or objects. Anything that waits (a command, a download, sleep, a
 * channel, await) lets go of the lock while it waits, so other tasks keep running.
 */
public final class Gil {
    private static final ReentrantLock LOCK = new ReentrantLock();

    private Gil() {
    }

    public static void acquire() {
        LOCK.lock();
    }

    public static void release() {
        while (LOCK.isHeldByCurrentThread()) LOCK.unlock();
    }

    /** Runs a waiting operation without holding the lock, then takes it back as before. */
    public static <T> T blocking(Supplier<T> op) {
        int held = LOCK.getHoldCount();
        for (int i = 0; i < held; i++) LOCK.unlock();
        try {
            return op.get();
        } finally {
            for (int i = 0; i < held; i++) LOCK.lock();
        }
    }

    public static void blocking(Runnable op) {
        blocking(() -> {
            op.run();
            return null;
        });
    }

    /** Thread.sleep that lets other tasks run and turns interruption into a quiet stop. */
    public static void sleep(long ms) {
        blocking(() -> {
            try {
                Thread.sleep(Math.max(0, ms));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Interrupted while sleeping.");
            }
        });
    }
}
