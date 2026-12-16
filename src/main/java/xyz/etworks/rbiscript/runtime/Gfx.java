package xyz.etworks.rbiscript.runtime;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Views drawn as real graphics, in E_DX Rose. The same layout makes a window ({@link ViewWindow}) and a picture
 * ({@code view.snapshot("view.png")}, which needs no screen, so it works in tests and on servers).
 *
 * <p>Layout is two passes: measure (how big each piece wants to be, given the width it may use), then place
 * (where it goes). Stacks share out spare room to their {@code Spacer}s.
 */
public final class Gfx {

    private Gfx() {
    }

    // ============================================================================================== theme

    /** E_DX Rose colours for one look. */
    public record Theme(Color bg, Color surface, Color border, Color text, Color dim, Color accent, Color accentText,
                        Color accentHover, Color accentDown, Color track) {
        public static final Theme DARK = new Theme(rgb(0x160c12), rgb(0x24131b), rgb(0x4a2735), rgb(0xfff4f6), rgb(0x9e8c99),
                rgb(0xe7a3ad), rgb(0x160c12), rgb(0xf3c1c9), rgb(0xc46b78), rgb(0x331a26));
        public static final Theme LIGHT = new Theme(rgb(0xfff4f6), rgb(0xf9e6ea), rgb(0xe7c3ca), rgb(0x24131b), rgb(0x7d6a77),
                rgb(0xc46b78), rgb(0xfff4f6), rgb(0xd5848f), rgb(0x9e4f5b), rgb(0xf1dfe3));

        static Theme of(Object v) {
            String name = v instanceof Sym s ? s.name : v == null ? "dark" : Values.str(v);
            return name.equals("light") ? LIGHT : DARK;
        }
    }

    static Color rgb(int v) {
        return new Color(v);
    }

    /** The named colours made deeper for the light look, so they read well on a pale background. */
    static final Map<String, String> LIGHT_COLOURS = Map.ofEntries(
            Map.entry("red", "#c2456a"), Map.entry("green", "#2f8a55"), Map.entry("amber", "#b5651a"),
            Map.entry("orange", "#b5651a"), Map.entry("yellow", "#a0700f"), Map.entry("blue", "#3a62ad"),
            Map.entry("sky", "#3f72bd"), Map.entry("cyan", "#2f8582"), Map.entry("lilac", "#7656c2"),
            Map.entry("purple", "#64449f"), Map.entry("pink", "#b8566a"), Map.entry("rose", "#b8566a"),
            Map.entry("blush", "#b8566a"), Map.entry("white", "#24131b"), Map.entry("grey", "#7d6a77"),
            Map.entry("gray", "#7d6a77"), Map.entry("dim", "#7d6a77"), Map.entry("snow", "#4f5f80"));

    /** A colour from a modifier: an E_DX Rose name (:red, :pink...) or "#rrggbb" (used as written). */
    static Color colour(Object c, Theme t) {
        if (c == null) return null;
        String hex = null;
        String name = c instanceof Sym s ? s.name : c instanceof String s && !s.startsWith("#") ? s : null;
        if (name != null) hex = (t == Theme.LIGHT ? LIGHT_COLOURS : Ui.COLOURS).get(name);
        else if (c instanceof String s && s.startsWith("#") && s.length() == 7) hex = s;
        return hex == null ? null : new Color(Integer.parseInt(hex.substring(1), 16));
    }

    /** Dark or light text, whichever reads better on {@code fill}. */
    static Color textOn(Color fill, Theme t) {
        double lum = (0.2126 * fill.getRed() + 0.7152 * fill.getGreen() + 0.0722 * fill.getBlue()) / 255;
        return lum > 0.55 ? rgb(0x160c12) : rgb(0xfff4f6);
    }

    // ============================================================================================== layout

    /** A placed piece: where it is and what's inside it. */
    public static final class Box {
        public final UINode node;
        public int x, y, w, h;
        public final List<Box> kids = new ArrayList<>();
        List<String> lines = List.of(); // text, wrapped to the width it has

        Box(UINode node) {
            this.node = node;
        }

        boolean contains(int px, int py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    static final int BASE = 15;
    static final int PAD = 20; // around the whole view
    private static final Map<String, BufferedImage> IMAGES = new ConcurrentHashMap<>();

    static Font font(UINode n) {
        Object f = n.props.get("font");
        int size = BASE;
        boolean bold = Values.truthy(n.props.get("bold"));
        if (f instanceof Sym s) {
            switch (s.name) {
                case "large_title" -> { size = 32; bold = true; }
                case "title" -> { size = 26; bold = true; }
                case "title2" -> { size = 21; bold = true; }
                case "headline" -> { size = 17; bold = true; }
                case "subheadline" -> size = 14;
                case "caption", "footnote" -> size = 12;
                case "mono", "code" -> {
                    return new Font(Font.MONOSPACED, bold ? Font.BOLD : Font.PLAIN, 14);
                }
                default -> {
                }
            }
        } else if (f instanceof Long l) {
            size = (int) Math.max(6, Math.min(200, l));
        } else if (f instanceof Double d) {
            size = (int) Math.max(6, Math.min(200, d));
        }
        if (n.kind.equals("Button")) bold = true;
        int style = (bold ? Font.BOLD : Font.PLAIN) | (Values.truthy(n.props.get("italic")) ? Font.ITALIC : 0);
        return new Font(Font.SANS_SERIF, style, size);
    }

    static int padding(UINode n) {
        Object p = n.props.get("padding");
        if (p == null) return 0;
        if (p instanceof Long l) return (int) l.longValue();
        if (p instanceof Double d) return d.intValue();
        return 8; // .padding() with no number
    }

    static int spacing(UINode n, int fallback) {
        Object s = n.props.get("spacing");
        return s instanceof Long l ? (int) l.longValue() : s instanceof Double d ? d.intValue() : fallback;
    }

    static Integer fixedWidth(UINode n) {
        Object w = n.props.get("width");
        if (w == null) w = n.props.get("frame");
        return w instanceof Long l ? Integer.valueOf((int) l.longValue()) : w instanceof Double d ? Integer.valueOf(d.intValue()) : null;
    }

    /**
     * Lays out a view's pieces in a column inside {@code width}. With a {@code height} (a window), spare room goes
     * to the Spacers; without one, the view is as tall as it needs.
     */
    public static Box layout(List<UINode> nodes, int width, Integer height, Graphics2D g) {
        UINode root = new UINode("VStack", null);
        root.props.put("spacing", 12L);
        root.children.addAll(nodes);
        Box b = measure(root, width - 2 * PAD, g);
        if (height != null) b.h = Math.max(b.h, height - 2 * PAD);
        place(b, PAD, PAD, width - 2 * PAD, b.h, g);
        return b;
    }

    static boolean stretches(UINode n) {
        return List.of("VStack", "Section", "Divider", "ProgressBar", "Toggle", "Group").contains(n.kind) && fixedWidth(n) == null;
    }

    /** Works out a box's size (and its children's) when it may use up to {@code max} pixels across. */
    static Box measure(UINode n, int max, Graphics2D g) {
        Box b = new Box(n);
        int pad = padding(n);
        Integer fixed = fixedWidth(n);
        int avail = Math.max(1, (fixed != null ? Math.min(fixed, max) : max) - 2 * pad);
        switch (n.kind) {
            case "Text" -> {
                FontMetrics fm = g.getFontMetrics(font(n));
                b.lines = wrap(Values.str(n.content), fm, avail);
                int w = 0;
                for (String l : b.lines) w = Math.max(w, fm.stringWidth(l));
                b.w = w;
                b.h = fm.getHeight() * b.lines.size();
            }
            case "Button" -> {
                FontMetrics fm = g.getFontMetrics(font(n));
                b.lines = List.of(Values.str(n.content));
                b.w = Math.min(avail, fm.stringWidth(b.lines.getFirst()) + 36);
                b.h = fm.getHeight() + 16;
            }
            case "Toggle" -> {
                FontMetrics fm = g.getFontMetrics(font(n));
                b.lines = List.of(Values.str(n.content));
                b.w = Math.max(avail, fm.stringWidth(b.lines.getFirst()) + 60);
                b.h = Math.max(26, fm.getHeight() + 6);
            }
            case "ProgressBar" -> {
                b.w = avail;
                b.h = 10;
            }
            case "Divider" -> {
                b.w = avail;
                b.h = 9;
            }
            case "Spacer" -> {
                b.w = 0;
                b.h = 0;
            }
            case "Image" -> {
                BufferedImage img = image(n.content);
                if (img != null) {
                    double scale = Math.min(1.0, (double) avail / img.getWidth());
                    b.w = (int) (img.getWidth() * scale);
                    b.h = (int) (img.getHeight() * scale);
                } else {
                    b.w = Math.min(avail, 160);
                    b.h = 90;
                }
            }
            case "HStack" -> {
                int gap = spacing(n, 10);
                int used = 0, tallest = 0, count = 0;
                for (UINode c : n.children) {
                    Box k = measure(c, Math.max(1, avail - used), g);
                    b.kids.add(k);
                    used += k.w + (count++ > 0 ? gap : 0);
                    tallest = Math.max(tallest, k.h);
                }
                boolean flex = n.children.stream().anyMatch(c -> c.kind.equals("Spacer"));
                b.w = flex ? avail : Math.min(avail, used);
                b.h = tallest;
            }
            case "ZStack" -> {
                for (UINode c : n.children) {
                    Box k = measure(c, avail, g);
                    b.kids.add(k);
                    b.w = Math.max(b.w, k.w);
                    b.h = Math.max(b.h, k.h);
                }
            }
            default -> { // VStack, Group, Section
                boolean section = n.kind.equals("Section");
                int inner = section ? 14 : 0;
                int gap = spacing(n, n.kind.equals("Group") ? 0 : 8);
                int y = 0, widest = 0;
                Object title = n.props.get("title");
                if (section && title != null) {
                    UINode t = new UINode("Text", Values.str(title));
                    t.props.put("font", Sym.of("caption"));
                    t.props.put("bold", true);
                    t.props.put("color", Sym.of("dim"));
                    Box tb = measure(t, avail - 2 * inner, g);
                    tb.node.props.put("__title", true);
                    b.kids.add(tb);
                    y += tb.h + 6;
                    widest = tb.w;
                }
                boolean first = true;
                for (UINode c : n.children) {
                    Box k = measure(c, avail - 2 * inner, g);
                    b.kids.add(k);
                    if (!first) y += gap;
                    first = false;
                    y += k.h;
                    widest = Math.max(widest, k.w);
                }
                b.w = section ? avail : widest + 2 * inner;
                b.h = y + 2 * inner;
            }
        }
        if (fixed != null) b.w = Math.min(fixed, max) - 2 * pad;
        b.w += 2 * pad;
        b.h += 2 * pad;
        return b;
    }

    /** Puts a measured box at (x, y) in a slot {@code w} wide and {@code h} tall, then its children. */
    static void place(Box b, int x, int y, int w, int h, Graphics2D g) {
        UINode n = b.node;
        int pad = padding(n);
        // stretchy pieces take the slot's width; others keep theirs and line up (default: leading)
        if (stretches(n)) b.w = w;
        b.x = x;
        b.y = y;
        int ix = x + pad, iy = y + pad, iw = b.w - 2 * pad, ih = b.h - 2 * pad;
        switch (n.kind) {
            case "HStack" -> {
                int gap = spacing(n, 10);
                int fixed = 0, spacers = 0;
                for (Box k : b.kids) {
                    if (k.node.kind.equals("Spacer")) spacers++;
                    else fixed += k.w;
                }
                fixed += gap * Math.max(0, b.kids.size() - 1);
                int spare = Math.max(0, iw - fixed);
                int cx = ix;
                for (Box k : b.kids) {
                    if (k.node.kind.equals("Spacer")) {
                        k.w = spacers == 0 ? 0 : spare / spacers;
                        k.x = cx;
                        k.y = iy;
                        k.h = ih;
                    } else {
                        place(k, cx, iy + (ih - k.h) / 2, k.w, k.h, g);
                    }
                    cx += k.w + gap;
                }
            }
            case "ZStack" -> {
                for (Box k : b.kids) place(k, ix + (iw - k.w) / 2, iy + (ih - k.h) / 2, iw, k.h, g);
            }
            case "VStack", "Group", "Section" -> {
                boolean section = n.kind.equals("Section");
                int inner = section ? 14 : 0;
                int gap = spacing(n, n.kind.equals("Group") ? 0 : 8);
                Object align = n.props.get("alignment");
                if (align == null) align = n.props.get("align");
                String al = align instanceof Sym s ? s.name : "leading";
                int cy = iy + inner;
                int spare = ih - b.kids.stream().mapToInt(k -> k.h).sum() - gap * Math.max(0, b.kids.size() - 1) - 2 * inner;
                long spacers = b.kids.stream().filter(k -> k.node.kind.equals("Spacer")).count();
                boolean first = true;
                for (Box k : b.kids) {
                    if (!first) cy += gap;
                    first = false;
                    if (k.node.kind.equals("Spacer")) {
                        k.x = ix;
                        k.y = cy;
                        k.w = iw;
                        k.h = spacers == 0 ? 0 : (int) Math.max(0, spare / spacers);
                        cy += k.h;
                        continue;
                    }
                    int slot = iw - 2 * inner;
                    int kx = ix + inner + (stretches(k.node) ? 0 : switch (al) {
                        case "center" -> (slot - k.w) / 2;
                        case "trailing" -> slot - k.w;
                        default -> 0;
                    });
                    place(k, kx, cy, slot, k.h, g);
                    cy += k.h;
                }
            }
            default -> {
            }
        }
    }

    /** Breaks text into lines that fit {@code width}, at spaces where it can, honouring its own newlines. */
    static List<String> wrap(String text, FontMetrics fm, int width) {
        List<String> out = new ArrayList<>();
        for (String para : text.split("\n", -1)) {
            if (fm.stringWidth(para) <= width) {
                out.add(para);
                continue;
            }
            StringBuilder line = new StringBuilder();
            for (String word : para.split(" ")) {
                String trial = line.isEmpty() ? word : line + " " + word;
                if (fm.stringWidth(trial) <= width) {
                    line.setLength(0);
                    line.append(trial);
                    continue;
                }
                if (!line.isEmpty()) out.add(line.toString());
                line.setLength(0);
                // a word too long for a line on its own is cut where it must be
                String w = word;
                while (fm.stringWidth(w) > width && w.length() > 1) {
                    int cut = w.length() - 1;
                    while (cut > 1 && fm.stringWidth(w.substring(0, cut)) > width) cut--;
                    out.add(w.substring(0, cut));
                    w = w.substring(cut);
                }
                line.append(w);
            }
            out.add(line.toString());
        }
        return out;
    }

    static BufferedImage image(Object content) {
        if (content == null) return null;
        String path = content instanceof RPath p ? p.toString() : Values.str(content);
        File f = new File(path);
        if (!f.isFile()) return null;
        return IMAGES.computeIfAbsent(f.getAbsolutePath(), k -> {
            try {
                return javax.imageio.ImageIO.read(f);
            } catch (IOException e) {
                return null;
            }
        });
    }

    // ============================================================================================== painting

    /** What the pointer is doing, so buttons can light up and press down. */
    public record Pointer(int x, int y, boolean down) {
        static final Pointer NONE = new Pointer(-1, -1, false);
    }

    public static void paint(Graphics2D g, Box root, int width, int height, Theme t, Pointer p) {
        hints(g);
        g.setColor(t.bg());
        g.fillRect(0, 0, width, height);
        draw(g, root, t, p);
    }

    static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    private static void draw(Graphics2D g, Box b, Theme t, Pointer p) {
        UINode n = b.node;
        int pad = padding(n);
        Color bg = colour(n.props.get("background"), t);
        if (bg != null) {
            g.setColor(bg);
            g.fill(new RoundRectangle2D.Float(b.x, b.y, b.w, b.h, 12, 12));
        }
        int x = b.x + pad, y = b.y + pad, w = b.w - 2 * pad, h = b.h - 2 * pad;
        Color own = colour(n.props.get("color"), t);
        if (own == null) own = colour(n.props.get("colour"), t);
        if (own == null) own = colour(n.props.get("foreground"), t);
        switch (n.kind) {
            case "Text" -> {
                g.setFont(font(n));
                g.setColor(own != null ? own : Values.truthy(n.props.get("dim")) ? t.dim() : t.text());
                FontMetrics fm = g.getFontMetrics();
                Object align = n.props.get("align");
                int ly = y + fm.getAscent();
                for (String line : b.lines) {
                    int lw = fm.stringWidth(line);
                    int lx = align instanceof Sym s && s.name.equals("center") ? x + (w - lw) / 2
                            : align instanceof Sym s2 && s2.name.equals("trailing") ? x + w - lw : x;
                    g.drawString(line, lx, ly);
                    if (Values.truthy(n.props.get("underline"))) g.fillRect(lx, ly + 2, lw, 1);
                    ly += fm.getHeight();
                }
            }
            case "Button" -> {
                boolean over = b.contains(p.x(), p.y());
                Color fill = own != null ? own : t.accent();
                if (over) fill = p.down() ? (own != null ? own.darker() : t.accentDown()) : (own != null ? own.brighter() : t.accentHover());
                g.setColor(fill);
                g.fill(new RoundRectangle2D.Float(x, y, w, h, h, h));
                g.setFont(font(n));
                FontMetrics fm = g.getFontMetrics();
                g.setColor(textOn(fill, t));
                String label = b.lines.getFirst();
                while (fm.stringWidth(label) > w - 20 && label.length() > 1) label = label.substring(0, label.length() - 2) + "…";
                g.drawString(label, x + (w - fm.stringWidth(label)) / 2, y + (h - fm.getHeight()) / 2 + fm.getAscent() + (p.down() && over ? 1 : 0));
            }
            case "Toggle" -> {
                boolean on = Values.truthy(n.props.get("on"));
                g.setFont(font(n));
                FontMetrics fm = g.getFontMetrics();
                g.setColor(own != null ? own : t.text());
                g.drawString(b.lines.getFirst(), x, y + (h - fm.getHeight()) / 2 + fm.getAscent());
                int sw = 44, sh = 24, sx = x + w - sw, sy = y + (h - sh) / 2;
                g.setColor(on ? t.accent() : t.track());
                g.fill(new RoundRectangle2D.Float(sx, sy, sw, sh, sh, sh));
                g.setColor(on ? t.accentText() : t.dim());
                int knob = sh - 6;
                g.fillOval(on ? sx + sw - knob - 3 : sx + 3, sy + 3, knob, knob);
            }
            case "ProgressBar" -> {
                double v = Values.toDouble(n.content == null ? 0.0 : n.content);
                double total = Values.toDouble(n.props.getOrDefault("total", 1.0));
                double f = total <= 0 ? 0 : Math.max(0, Math.min(1, v / total));
                g.setColor(t.track());
                g.fill(new RoundRectangle2D.Float(x, y, w, h, h, h));
                g.setColor(own != null ? own : t.accent());
                if (f > 0) g.fill(new RoundRectangle2D.Float(x, y, Math.max(h, (float) (w * f)), h, h, h));
            }
            case "Divider" -> {
                g.setColor(t.border());
                g.fillRect(x, y + h / 2, w, 1);
            }
            case "Image" -> {
                BufferedImage img = image(n.content);
                if (img != null) {
                    g.drawImage(img, x, y, w, h, null);
                } else {
                    g.setColor(t.surface());
                    g.fill(new RoundRectangle2D.Float(x, y, w, h, 12, 12));
                    g.setColor(t.dim());
                    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                    String label = "image " + Values.str(n.content);
                    FontMetrics fm = g.getFontMetrics();
                    g.drawString(label, x + (w - fm.stringWidth(label)) / 2, y + h / 2 + fm.getAscent() / 2);
                }
            }
            case "Section" -> {
                g.setColor(t.surface());
                g.fill(new RoundRectangle2D.Float(x, y, w, h, 14, 14));
                g.setColor(t.border());
                g.setStroke(new BasicStroke(1f));
                g.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, w - 1, h - 1, 14, 14));
            }
            default -> {
            }
        }
        for (Box k : b.kids) draw(g, k, t, p);
    }

    // ============================================================================================== pictures

    /** Draws the pieces to a PNG ({@code scale} 2 for a sharp picture) and returns its size in view pixels. */
    public static int[] snapshot(List<UINode> nodes, File out, int width, Integer height, Theme t, double scale) throws IOException {
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D pg = probe.createGraphics();
        hints(pg);
        Box root = layout(nodes, width, height, pg);
        pg.dispose();
        int h = height != null ? height : root.h + 2 * PAD;
        BufferedImage img = new BufferedImage((int) Math.round(width * scale), (int) Math.round(h * scale), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.scale(scale, scale);
        paint(g, root, width, h, t, Pointer.NONE);
        g.dispose();
        File parent = out.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("can't make " + parent);
        String name = out.getName().toLowerCase(java.util.Locale.ROOT);
        String format = name.endsWith(".jpg") || name.endsWith(".jpeg") ? "jpg" : "png";
        if (!javax.imageio.ImageIO.write(img, format, out)) throw new IOException("can't write a " + format + " picture");
        return new int[]{width, h};
    }

    /** The placed pieces as tables (kind, text, x, y, width, height), for tests and for finding things. */
    public static List<Object> boxes(Box root) {
        List<Object> out = new ArrayList<>();
        collect(root, out, true);
        return out;
    }

    private static void collect(Box b, List<Object> out, boolean root) {
        if (!root && !b.node.props.containsKey("__title")) {
            RTable t = new RTable();
            t.put("kind", b.node.kind);
            if (b.node.content != null) t.put("text", Values.str(b.node.content));
            t.put("x", (long) b.x);
            t.put("y", (long) b.y);
            t.put("width", (long) b.w);
            t.put("height", (long) b.h);
            out.add(t);
        }
        for (Box k : b.kids) collect(k, out, false);
    }

    /** The button or toggle under a point, or null. */
    static UINode hit(Box b, int x, int y) {
        for (int i = b.kids.size() - 1; i >= 0; i--) {
            UINode inner = hit(b.kids.get(i), x, y);
            if (inner != null) return inner;
        }
        if ((b.node.kind.equals("Button") || b.node.kind.equals("Toggle")) && b.contains(x, y)) return b.node;
        return null;
    }
}
