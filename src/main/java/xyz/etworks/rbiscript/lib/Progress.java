package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.runtime.*;

/** {@code term.progress(total)}: a progress bar in E_DX Rose. tick() moves it on, done() finishes it. */
final class Progress {

    private Progress() {
    }

    static RTable create(Interpreter in, long total, String label) {
        RTable t = new RTable();
        long[] done = {0};
        Runnable draw = () -> {
            double frac = total <= 0 ? 1 : Math.min(1, (double) done[0] / total);
            int filled = (int) Math.round(frac * 24);
            String bar = in.colour("#e7a3ad", "█".repeat(filled)) + in.colour("#331a26", "░".repeat(24 - filled));
            String line = (label.isEmpty() ? "" : label + " ") + bar + " " + Math.round(frac * 100) + "% (" + done[0] + "/" + total + ")";
            if (in.color) in.out.print("\r\u001b[2K" + line);
            else if (done[0] == total) in.out.print(line);
            in.out.flush();
        };
        t.put("tick", new NativeFn("tick", a -> {
            done[0] = Math.min(total, done[0] + (a.size() > 0 ? a.integer(0) : 1));
            draw.run();
            return done[0];
        }));
        t.put("set", new NativeFn("set", a -> {
            done[0] = Math.min(total, a.integer(0));
            draw.run();
            return done[0];
        }));
        t.put("done", new NativeFn("done", a -> {
            done[0] = total;
            draw.run();
            in.out.println();
            return null;
        }));
        t.put("total", total);
        return t;
    }
}
