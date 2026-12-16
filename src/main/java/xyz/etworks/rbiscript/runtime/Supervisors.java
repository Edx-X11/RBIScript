package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Erlang-style supervisors. Each {@code spawn} in the block is a child task; when one fails, it's started again
 * (one_for_one), waiting a little longer each time. More than {@code max_restarts} restarts within
 * {@code within} (60 seconds by default) and the supervisor gives up and stops. Children that finish normally stay
 * finished, unless {@code restart: :always}. The program keeps running while a supervisor does.
 */
final class Supervisors {

    private Supervisors() {
    }

    static RTable start(Interpreter in, Node.Supervisor sv, Env env) {
        long maxRestarts = 5;
        long withinMs = 60_000;
        String strategy = "one_for_one";
        boolean always = false;
        for (Node.Arg a : sv.args()) {
            Object v = in.eval(a.value(), env);
            switch (a.name() == null ? "" : a.name()) {
                case "max_restarts" -> maxRestarts = Types.toLong(v);
                case "within", "period" -> withinMs = Interpreter.toMillis(v);
                case "strategy" -> strategy = v instanceof Sym s ? s.name : Values.str(v);
                case "restart" -> always = v instanceof Sym s && (s.name.equals("always") || s.name.equals("permanent"));
                default -> throw RbisException.type("supervisor takes strategy:, max_restarts:, within: and restart:, not "
                        + (a.name() == null ? "a value without a name" : a.name() + ":") + ".");
            }
        }
        if (!strategy.equals("one_for_one")) {
            throw RbisException.of("UnsupportedError", "Only strategy: :one_for_one is supported so far.").error
                    .hint("one_for_one restarts just the task that failed.").raise();
        }
        RTable handle = new RTable();
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicInteger restarts = new AtomicInteger();
        List<Long> recent = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(sv.children().size());
        handle.put("name", sv.name());
        handle.put("status", Sym.of("running"));
        in.keepAlive.incrementAndGet();
        final long max = maxRestarts, window = withinMs;
        final boolean restartAlways = always;
        for (Node child : sv.children()) {
            String label = describe(child);
            Thread t = Thread.ofVirtual().name("rbis-supervised").unstarted(() -> {
                int attempt = 0;
                try {
                    while (!stopped.get()) {
                        Gil.acquire();
                        boolean failed = false;
                        try {
                            if (child instanceof Node.Block b) in.execStatements(b.stmts(), new Env(env));
                            else in.eval(child, env);
                        } catch (RbisException e) {
                            failed = true;
                            if (!stopped.get()) {
                                in.err.println(in.colour("#f0a359", "↻ " + sv.name() + ": " + label + " failed: ")
                                        + e.error.kind + ": " + e.error.message);
                            }
                        } catch (RuntimeException e) {
                            failed = !(e.getClass().getSimpleName().endsWith("Signal"));
                        } finally {
                            Gil.release();
                        }
                        if (stopped.get()) break;
                        if (!failed && !restartAlways) break;
                        long now = System.currentTimeMillis();
                        synchronized (recent) {
                            recent.add(now);
                            recent.removeIf(x -> now - x > window);
                            restarts.incrementAndGet();
                            if (recent.size() > max) {
                                stopped.set(true);
                                handle.put("status", Sym.of("failed"));
                                in.err.println(in.colour("#ec7a98", "✗ " + sv.name() + ": more than " + max + " restarts in "
                                        + (window / 1000) + " s, so it stopped."));
                                for (Thread other : threads) if (other != Thread.currentThread()) other.interrupt();
                                break;
                            }
                        }
                        attempt = failed ? attempt + 1 : 0;
                        long backoff = failed ? Math.min(5000, 100L << Math.min(attempt, 6)) : 0;
                        try {
                            Thread.sleep(backoff);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }
                } finally {
                    done.countDown();
                }
            });
            threads.add(t);
        }
        // when every child has ended, the supervisor no longer keeps the program running
        Thread.ofVirtual().start(() -> {
            try {
                done.await();
            } catch (InterruptedException ignored) {
                // stopping anyway
            }
            if (handle.get("status") instanceof Sym s && s.name.equals("running")) handle.put("status", Sym.of("finished"));
            in.keepAlive.decrementAndGet();
        });
        handle.put("restarts", new NativeFn("restarts", a -> (long) restarts.get()));
        handle.put("stop", new NativeFn("stop", a -> {
            stopped.set(true);
            handle.put("status", Sym.of("stopped"));
            for (Thread t : threads) t.interrupt();
            return null;
        }));
        handle.put("wait", new NativeFn("wait", a -> {
            Gil.blocking(() -> {
                try {
                    done.await();
                } catch (InterruptedException ignored) {
                    // give up waiting
                }
            });
            if (handle.get("status") instanceof Sym st && st.name.equals("running")) handle.put("status", Sym.of("finished"));
            return handle.get("status");
        }));
        for (Thread t : threads) t.start();
        return handle;
    }

    private static String describe(Node n) {
        if (n instanceof Node.Call c && c.callee() instanceof Node.Ident id) return id.name() + "()";
        if (n instanceof Node.Call c && c.callee() instanceof Node.Member m) return m.name() + "()";
        if (n instanceof Node.Block) return "a block";
        return "a task";
    }
}
