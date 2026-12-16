package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.SynchronousQueue;

/**
 * A Lua-style coroutine. The body runs on its own virtual thread and the two sides hand control back and forth:
 * {@code resume()} runs the body until it calls {@code yield(x)} (giving x back) or returns (giving its value back).
 */
public final class RCoroutine {
    static final ThreadLocal<RCoroutine> CURRENT = new ThreadLocal<>();
    private final SynchronousQueue<Object[]> toBody = new SynchronousQueue<>();
    private final SynchronousQueue<Object[]> toCaller = new SynchronousQueue<>();
    private final Runnable start;
    private volatile boolean started;

    /** :ready before the first resume, :suspended between yields, :done after it returns (like Lua's status). */
    public Sym status() {
        return Sym.of(done ? "done" : started ? "suspended" : "ready");
    }
    public volatile boolean done;
    private volatile Object result;

    /** {@code body} runs the coroutine's code and returns its final value. */
    public RCoroutine(java.util.function.Supplier<Object> body) {
        this.start = () -> {
            CURRENT.set(this);
            Object[] first = take(toBody);
            Object[] reply;
            Gil.acquire();
            try {
                Object v = body.get();
                reply = new Object[]{"return", v};
            } catch (RbisException e) {
                reply = new Object[]{"error", e};
            } catch (RuntimeException e) {
                reply = new Object[]{"error", RbisException.of("Error", String.valueOf(e))};
            } finally {
                Gil.release();
            }
            done = true;
            put(toCaller, reply);
        };
    }

    public static RCoroutine current() {
        return CURRENT.get();
    }

    public Object resume(Object sendValue) {
        if (done) throw RbisException.of("ValueError", "This coroutine has already finished.").error.hint("Check .done before resuming.").raise();
        if (!started) {
            started = true;
            Thread.ofVirtual().name("rbis-coroutine").start(start);
        }
        Object[] reply = Gil.blocking(() -> {
            put(toBody, new Object[]{"resume", sendValue});
            return take(toCaller);
        });
        if (reply[0].equals("error")) throw (RbisException) reply[1];
        if (reply[0].equals("return")) result = reply[1];
        return reply[1];
    }

    /** Called from inside the body: hands {@code v} to whoever resumed, and waits to be resumed again. */
    public Object yieldValue(Object v) {
        Object[] back = Gil.blocking(() -> {
            put(toCaller, new Object[]{"yield", v});
            return take(toBody);
        });
        return back[1];
    }

    public Object result() {
        return result;
    }

    private static Object[] take(SynchronousQueue<Object[]> q) {
        try {
            return q.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RbisException.of("TimeoutError", "Coroutine interrupted.");
        }
    }

    private static void put(SynchronousQueue<Object[]> q, Object[] v) {
        try {
            q.put(v);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RbisException.of("TimeoutError", "Coroutine interrupted.");
        }
    }

    @Override
    public String toString() {
        return "<coroutine " + (done ? "done" : started ? "suspended" : "ready") + ">";
    }
}
