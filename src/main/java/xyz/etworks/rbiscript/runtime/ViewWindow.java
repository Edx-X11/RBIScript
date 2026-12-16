package xyz.etworks.rbiscript.runtime;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code view.show()}: a view in a window of its own. It redraws a few times a second (so @state changes show up
 * by themselves), buttons and toggles work, and the program keeps running until the window is closed.
 *
 * <p>The window's thread only takes the shared lock to ask the view for its pieces; clicks run on the script's
 * own timer queue, so they take turns with the rest of the script like everything else.
 */
final class ViewWindow {

    private ViewWindow() {
    }

    static RTable show(Interpreter in, RObject view, String title, int width, Integer height, Gfx.Theme theme) {
        if (GraphicsEnvironment.isHeadless()) {
            throw RbisException.of("UnsupportedError", "There's no screen here, so " + view.cls.name + " can't open a window.").error
                    .hint("view.snapshot(\"view.png\") draws it to a picture instead.").raise();
        }
        AtomicBoolean open = new AtomicBoolean(true);
        RTable handle = new RTable();
        handle.put("title", title);
        in.keepAlive.incrementAndGet();
        Runnable closed = () -> {
            if (open.compareAndSet(true, false)) in.keepAlive.decrementAndGet();
        };
        JFrame[] frameRef = new JFrame[1];
        SwingUtilities.invokeLater(() -> {
            Canvas canvas = new Canvas(in, view, theme);
            JFrame f = new JFrame(title);
            frameRef[0] = f;
            f.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            f.getContentPane().setBackground(theme.bg());
            f.add(canvas);
            canvas.refresh();
            int h = height != null ? height : Math.min(820, Math.max(160, canvas.naturalHeight(width)));
            canvas.setPreferredSize(new Dimension(width, h));
            f.pack();
            f.setMinimumSize(new Dimension(240, 120));
            f.setLocationByPlatform(true);
            f.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent e) {
                    canvas.timer.stop();
                    closed.run();
                }
            });
            f.setVisible(true);
            canvas.timer.start();
        });
        handle.put("close", new NativeFn("close", a -> {
            SwingUtilities.invokeLater(() -> {
                if (frameRef[0] != null) frameRef[0].dispose();
                else closed.run();
            });
            return null;
        }));
        handle.put("is_open", new NativeFn("is_open", a -> open.get()));
        return handle;
    }

    /** Draws the view; asks it for fresh pieces several times a second. */
    private static final class Canvas extends JComponent {
        final Interpreter in;
        final RObject view;
        final Gfx.Theme theme;
        final Timer timer;
        volatile List<UINode> nodes = List.of();
        Gfx.Box root;
        Gfx.Pointer pointer = Gfx.Pointer.NONE;
        String problem;

        Canvas(Interpreter in, RObject view, Gfx.Theme theme) {
            this.in = in;
            this.view = view;
            this.theme = theme;
            this.timer = new Timer(150, e -> {
                refresh();
                repaint();
            });
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    pointer = new Gfx.Pointer(e.getX(), e.getY(), false);
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    pointer = Gfx.Pointer.NONE;
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    pointer = new Gfx.Pointer(e.getX(), e.getY(), true);
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    pointer = new Gfx.Pointer(e.getX(), e.getY(), false);
                    UINode hit = root == null ? null : Gfx.hit(root, e.getX(), e.getY());
                    if (hit != null) click(hit);
                    repaint();
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
        }

        /** Asks the view for its pieces (under the lock, briefly). */
        void refresh() {
            Gil.enter();
            try {
                nodes = in.renderView(view);
                problem = null;
            } catch (RbisException e) {
                problem = e.error.kind + ": " + e.error.message;
            } finally {
                Gil.exit();
            }
        }

        void click(UINode n) {
            if (n.action == null) return;
            in.runLater("a click in " + view.cls.name, () -> {
                if (n.kind.equals("Toggle")) in.call(n.action, !Values.truthy(n.props.get("on")));
                else in.call(n.action);
            });
            // show the result as soon as it's there
            new Timer(40, e -> {
                refresh();
                repaint();
                ((Timer) e.getSource()).stop();
            }).start();
        }

        int naturalHeight(int width) {
            BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = probe.createGraphics();
            Gfx.hints(g);
            Gfx.Box b = Gfx.layout(nodes, width, null, g);
            g.dispose();
            return b.h + 2 * Gfx.PAD;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            Gfx.hints(g);
            root = Gfx.layout(nodes, getWidth(), getHeight(), g);
            Gfx.paint(g, root, getWidth(), getHeight(), theme, pointer);
            if (problem != null) {
                g.setColor(Gfx.rgb(0xec7a98));
                g.drawString(problem, Gfx.PAD, getHeight() - Gfx.PAD);
            }
            g.dispose();
        }
    }
}
