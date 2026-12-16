package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Erlang-style supervisors. Each {@code spawn} in the block is a child task. When one fails, the strategy says
 * what starts again:
 * <ul>
 *   <li>{@code :one_for_one} (the default): just the task that failed;</li>
 *   <li>{@code :one_for_all}: every task that's still running is stopped, then they all start again (for tasks
 *       that depend on each other);</li>
 *   <li>{@code :rest_for_one}: the failed task and the tasks listed after it (for a chain where later tasks
 *       depend on earlier ones).</li>
 * </ul>
 * Restarts wait a little longer each time. More than {@code max_restarts} restarts within {@code within} (60
 * seconds by default) and the supervisor gives up and stops everything. Tasks that finish normally stay finished,
 * unless {@code restart: :always}. The program keeps running while a supervisor does.
 *
 * <p>One coordinator thread makes every decision, so restarts never overlap. A stopped task is interrupted: it
 * stops at its next loop round, function call or wait. Each start is a new "generation"; a task stopped on purpose
 * reports an old generation, which the coordinator ignores.
 */
final class Supervisors {

    private static final List<String> STRATEGIES = List.of("one_for_one", "one_for_all", "rest_for_one");

    private Supervisors() {
    }

    /** One child: its code, and the thread running its current generation. */
    private static final class Child {
        final int index;
        final Node node;
        final String label;
        volatile Thread thread;
        volatile int generation;
        volatile boolean running;
        volatile boolean finished;
        int attempt;

        Child(int index, Node node, String label) {
            this.index = index;
            this.node = node;
            this.label = label;
        }
    }

    /** What a child's thread reports when it ends. */
    private record Ended(Child child, int generation, boolean failed, String why) {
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
        if (!STRATEGIES.contains(strategy)) {
            String near = Suggest.closest(strategy, STRATEGIES);
            throw RbisException.of("ValueError", "There's no supervisor strategy :" + strategy + ".").error
                    .hint((near != null ? "Did you mean :" + near + "? " : "")
                            + "Strategies: :one_for_one (just the failed task), :one_for_all (every task), "
                            + ":rest_for_one (the failed task and the ones after it).").raise();
        }

        List<Child> children = new ArrayList<>();
        for (Node n : sv.children()) children.add(new Child(children.size(), n, describe(n)));
        RTable handle = new RTable();
        AtomicBoolean stopping = new AtomicBoolean();
        AtomicInteger restarts = new AtomicInteger();
        LinkedBlockingQueue<Ended> ended = new LinkedBlockingQueue<>();
        CompletableFuture<Void> finished = new CompletableFuture<>();
        handle.put("name", sv.name());
        handle.put("strategy", Sym.of(strategy));
        handle.put("status", Sym.of("running"));
        in.keepAlive.incrementAndGet();

        final long max = maxRestarts, window = withinMs;
        final boolean restartAlways = always;
        final String how = strategy;

        Thread coordinator = Thread.ofVirtual().name("rbis-supervisor-" + sv.name()).unstarted(() -> {
            List<Long> recent = new ArrayList<>();
            try {
                for (Child c : children) launch(in, sv, env, c, ended, stopping);
                while (true) {
                    if (children.stream().noneMatch(c -> c.running)) break; // everything has ended
                    Ended e = ended.take();
                    Child c = e.child();
                    if (e.generation() != c.generation) continue; // stopped on purpose for a restart
                    c.running = false;
                    if (stopping.get()) continue;
                    if (e.failed()) {
                        in.err.println(in.colour("#f0a359", "↻ " + sv.name() + ": " + c.label + " failed: ") + e.why());
                    }
                    if (!e.failed() && !restartAlways) {
                        c.finished = true;
                        c.attempt = 0;
                        continue;
                    }
                    long now = System.currentTimeMillis();
                    recent.add(now);
                    recent.removeIf(x -> now - x > window);
                    if (recent.size() > max) {
                        stopping.set(true);
                        handle.put("status", Sym.of("failed"));
                        in.err.println(in.colour("#ec7a98", "✗ " + sv.name() + ": more than " + max + " restarts in "
                                + Math.max(1, window / 1000) + " s, so it stopped."));
                        stopAll(children);
                        break;
                    }
                    // which tasks start again
                    List<Child> group = new ArrayList<>();
                    for (Child o : children) {
                        boolean inGroup = switch (how) {
                            case "one_for_all" -> o == c || o.running;
                            case "rest_for_one" -> o == c || (o.index > c.index && o.running);
                            default -> o == c;
                        };
                        if (inGroup) group.add(o);
                    }
                    for (Child o : group) if (o != c) stop(o);
                    if (group.size() > 1) {
                        in.err.println(in.colour("#f0a359", "↻ " + sv.name() + ": restarting " + group.size()
                                + " tasks (" + how + ")"));
                    }
                    restarts.addAndGet(group.size());
                    c.attempt = e.failed() ? c.attempt + 1 : 0;
                    long backoff = e.failed() ? Math.min(5000, 100L << Math.min(c.attempt, 6)) : 0;
                    if (backoff > 0) Thread.sleep(backoff);
                    if (stopping.get()) break;
                    for (Child o : group) launch(in, sv, env, o, ended, stopping);
                }
            } catch (InterruptedException ignored) {
                stopAll(children);
            } finally {
                if (handle.get("status") instanceof Sym s && s.name.equals("running")) handle.put("status", Sym.of("finished"));
                finished.complete(null);
                in.keepAlive.decrementAndGet();
            }
        });

        handle.put("restarts", new NativeFn("restarts", a -> (long) restarts.get()));
        handle.put("running", new NativeFn("running", a -> (long) children.stream().filter(c -> c.running).count()));
        handle.put("stop", new NativeFn("stop", a -> {
            if (stopping.compareAndSet(false, true)) {
                handle.put("status", Sym.of("stopped"));
                // the tasks need the lock to wind down, so wait for them without holding it
                Gil.blocking(() -> stopAll(children));
                coordinator.interrupt();
            }
            return null;
        }));
        handle.put("wait", new NativeFn("wait", a -> {
            Object t = a.arg(0, "timeout", null);
            Gil.blocking(() -> {
                try {
                    if (t == null) finished.get();
                    else finished.get(Interpreter.toMillis(t), TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    // timed out or interrupted: report the status as it is
                }
            });
            return handle.get("status");
        }));
        coordinator.start();
        return handle;
    }

    /** Starts a new generation of a child on its own virtual thread. */
    private static void launch(Interpreter in, Node.Supervisor sv, Env env, Child c, LinkedBlockingQueue<Ended> ended,
                               AtomicBoolean stopping) {
        int gen = ++c.generation;
        c.running = true;
        c.finished = false;
        c.thread = Thread.ofVirtual().name("rbis-supervised").start(() -> {
            boolean failed = false;
            String why = null;
            Gil.acquire();
            try {
                if (c.node instanceof Node.Block b) in.execStatements(b.stmts(), new Env(env));
                else in.eval(c.node, env);
            } catch (RbisException e) {
                failed = true;
                why = e.error.kind + ": " + e.error.message;
            } catch (Gil.StopSignal stop) {
                // stopped on purpose
            } catch (RuntimeException e) {
                failed = !(e.getClass().getSimpleName().endsWith("Signal"));
                why = String.valueOf(e);
            } finally {
                Gil.release();
                ended.add(new Ended(c, gen, failed && !stopping.get(), why));
            }
        });
    }

    /** Asks a running child to stop and waits briefly for it (a command it's running may take a moment). */
    private static void stop(Child c) {
        Thread t = c.thread;
        c.generation++; // whatever it reports now is old news
        c.running = false;
        if (t == null || !t.isAlive()) return;
        t.interrupt();
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void stopAll(List<Child> children) {
        for (Child c : children) if (c.running) stop(c);
    }

    private static String describe(Node n) {
        if (n instanceof Node.Call c && c.callee() instanceof Node.Ident id) return id.name() + "()";
        if (n instanceof Node.Call c && c.callee() instanceof Node.Member m) return m.name() + "()";
        if (n instanceof Node.Block) return "a block";
        return "a task";
    }
}
