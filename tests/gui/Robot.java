import java.awt.event.InputEvent;

/** Clicks at (x, y) n times on the screen in DISPLAY, like a person would. For tests/gui/run.sh. */
public class Robot {
    public static void main(String[] a) throws Exception {
        java.awt.Robot r = new java.awt.Robot();
        int x = Integer.parseInt(a[0]), y = Integer.parseInt(a[1]), n = Integer.parseInt(a[2]);
        for (int i = 0; i < n; i++) {
            r.mouseMove(x, y);
            r.mousePress(InputEvent.BUTTON1_DOWN_MASK);
            r.delay(60);
            r.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
            r.delay(300);
        }
    }
}
