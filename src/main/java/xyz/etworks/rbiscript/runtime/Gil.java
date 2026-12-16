package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One lock for running RBIScript code, like Python's GIL: spawned tasks, coroutines and {@code after} timers take
 * turns, so scripts never see half-changed lists or objects. Anything that waits (a command, a download, sleep, a
 * channel, await) lets go of the lock while it waits, so other tasks keep running.
 */
public final class Gil {
    /** Fair, so a task that hands over its turn really lets the next one in. */
    private static final ReentrantLock LOCK = new ReentrantLock(true);
    private static int ticks;

    private Gil() {
    }

    public static void acquire() {
        LOCK.lock();
    }

    /** Takes one hold on the lock (the script itself, a REPL line, a test); pair with {@link #exit()}. */
    public static void enter() {
        LOCK.lock();
    }

    public static void exit() {
        if (LOCK.isHeldByCurrentThread()) LOCK.unlock();
    }

    /**
     * Called as loops go round and functions are called. Every so often it hands the turn to a waiting task, so a
     * busy loop can't starve the others (like Python's switch interval), and it stops a task that has been asked
     * to stop (a supervisor restarting its siblings, a cancelled task).
     */
    public static void checkpoint() {
        if (Thread.currentThread().isInterrupted() && Thread.currentThread().isVirtual()) {
            Thread.interrupted();
            throw new StopSignal();
        }
        if ((++ticks & 1023) != 0) return;
        if (!LOCK.isHeldByCurrentThread() || !LOCK.hasQueuedThreads()) return;
        int held = LOCK.getHoldCount();
        for (int i = 0; i < held; i++) LOCK.unlock();
        Thread.yield();
        for (int i = 0; i < held; i++) LOCK.lock();
    }

    /** Unwinds a task that was asked to stop. Not an RBIScript error: try/catch can't catch it. */
    public static final class StopSignal extends RuntimeException {
        public StopSignal() {
            super(null, null, false, false);
        }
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
