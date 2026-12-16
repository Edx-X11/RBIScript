package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * SwiftUI-style views, rendered as text in the terminal. {@code VStack}, {@code HStack}, {@code Text}, {@code Button},
 * {@code Spacer} and {@code Divider} build a tree; {@code view.render()} draws it in a rounded box, and
 * {@code view.press("Label")} runs a button's action and draws it again, so views can be tried and tested in a script.
 */
public final class Ui {

    private Ui() {
    }

    static Map<String, String> COLOURS = Map.ofEntries(
            Map.entry("red", "#ec7a98"), Map.entry("green", "#8fd6a5"), Map.entry("amber", "#f0a359"),
            Map.entry("orange", "#f0a359"), Map.entry("yellow", "#f0a359"), Map.entry("blue", "#6694d9"),
            Map.entry("sky", "#8cb0e8"), Map.entry("cyan", "#78c2c0"), Map.entry("lilac", "#b9a0f0"),
            Map.entry("purple", "#8c6bc7"), Map.entry("pink", "#e7a3ad"), Map.entry("rose", "#e7a3ad"),
            Map.entry("blush", "#f3c1c9"), Map.entry("white", "#fff4f6"), Map.entry("grey", "#9e8c99"),
            Map.entry("gray", "#9e8c99"), Map.entry("dim", "#b9a0a7"), Map.entry("snow", "#e0e6f5"));

    public static void install(Interpreter in, Env g) {
        container(in, g, "VStack");
        container(in, g, "HStack");
        container(in, g, "ZStack");
        container(in, g, "Group");
        container(in, g, "Section");
        g.define("Text", new NativeFn("Text", a -> new UINode("Text", a.size() > 0 ? a.get(0) : "")), false);
        g.define("Label", new NativeFn("Label", a -> new UINode("Text", a.size() > 0 ? a.get(0) : "")), false);
        g.define("Spacer", new NativeFn("Spacer", a -> new UINode("Spacer", null)), false);
        g.define("Divider", new NativeFn("Divider", a -> new UINode("Divider", null)), false);
        g.define("Image", new NativeFn("Image", a -> { // the picture is read later, when it's drawn: check now
            if (a.size() > 0 && Caps.limited()) Caps.read(Fs.path(in, a.get(0)));
            return new UINode("Image", a.size() > 0 ? a.get(0) : "");
        }), false);
        g.define("Button", new NativeFn("Button", a -> {
            UINode b = new UINode("Button", a.str(0));
            b.action = a.block != null ? a.block : a.size() > 1 && a.get(1) instanceof RCallable c ? c : (RCallable) a.named("action", null);
            return b;
        }), false);
        g.define("Toggle", new NativeFn("Toggle", a -> { // Toggle("Wi-Fi", is_on: wifi) { |on| wifi = on }
            UINode t = new UINode("Toggle", a.str(0));
            t.props.put("on", a.arg(1, "is_on", false));
            t.action = a.block != null ? a.block : a.named("action", null) instanceof RCallable c ? c : null;
            return t;
        }), false);
        g.define("ProgressBar", new NativeFn("ProgressBar", a -> {
            UINode t = new UINode("ProgressBar", a.get(0, 0.0));
            t.props.put("total", a.named("total", 1.0));
            return t;
        }), false);
        g.define("render", new NativeFn("render", a -> {
            Object v = a.get(0);
            String text;
            if (v instanceof RObject o && o.cls.kind.equals("view")) text = render(in, in.renderView(o));
            else if (v instanceof UINode n) text = render(in, List.of(n));
            else if (v instanceof List<?> l) {
                List<UINode> nodes = new ArrayList<>();
                for (Object x : l) if (x instanceof UINode n) nodes.add(n);
                text = render(in, nodes);
            } else throw RbisException.type("render() draws a view or view pieces, not " + Values.typeName(v) + ".");
            in.out.println(text);
            return text;
        }), false);
    }

    private static void container(Interpreter in, Env g, String kind) {
        g.define(kind, new NativeFn(kind, a -> {
            UINode n = new UINode(kind, null);
            n.props.putAll(a.named);
            if (a.block != null) n.children.addAll(in.collect(() -> in.call(a.block)));
            for (Object o : a.pos) if (o instanceof UINode c) n.children.add(c);
            return n;
        }), false);
    }

    /** Modifiers: {@code Text("x").color(:red).bold()} set properties and give the same node back. */
    static Object nodeMember(Interpreter in, UINode n, String name) {
        return switch (name) {
            case "color", "colour", "foreground", "bold", "italic", "dim", "padding", "font", "frame", "background",
                    "underline", "align", "width" -> new NativeFn(name, a -> {
                n.props.put(name, a.size() > 0 ? a.get(0) : Boolean.TRUE);
                return n;
            });
            case "kind" -> n.kind;
            case "text", "content" -> n.content;
            case "children" -> new ArrayList<Object>(n.children);
            case "props" -> RTable.of(n.props);
            case "press", "tap" -> new NativeFn(name, a -> n.action == null ? null : in.call(n.action));
            default -> Methods.NONE;
        };
    }

    /** Runs the action of the button labelled {@code label}, then returns the view drawn again. */
    static Object press(Interpreter in, RObject view, String label) {
        UINode b = find(in.renderView(view), label);
        if (b == null) throw RbisException.value(view.cls.name + " has no button or toggle called \"" + label + "\".");
        if (b.action != null) {
            if (b.kind.equals("Toggle")) in.call(b.action, !Values.truthy(b.props.get("on")));
            else in.call(b.action);
        }
        return render(in, in.renderView(view));
    }

    private static UINode find(List<UINode> nodes, String label) {
        for (UINode n : nodes) {
            if ((n.kind.equals("Button") || n.kind.equals("Toggle")) && label.equals(n.content)) return n;
            UINode inner = find(n.children, label);
            if (inner != null) return inner;
        }
        return null;
    }

    // ============================================================================================== drawing

    public static String render(Interpreter in, List<UINode> nodes) {
        List<String> lines = new ArrayList<>();
        for (UINode n : nodes) lines.addAll(draw(in, n));
        int w = 0;
        for (String l : lines) w = Math.max(w, visible(l));
        w = Math.max(w, 10);
        StringBuilder sb = new StringBuilder();
        String border = "#4a2735";
        sb.append(in.colour(border, "╭" + "─".repeat(w + 2) + "╮")).append('\n');
        for (String l : lines) {
            if (l.equals("\u0000divider")) {
                sb.append(in.colour(border, "├" + "─".repeat(w + 2) + "┤")).append('\n');
                continue;
            }
            sb.append(in.colour(border, "│ ")).append(l).append(" ".repeat(w - visible(l))).append(in.colour(border, " │")).append('\n');
        }
        sb.append(in.colour(border, "╰" + "─".repeat(w + 2) + "╯"));
        return sb.toString();
    }

    private static List<String> draw(Interpreter in, UINode n) {
        List<String> out = new ArrayList<>();
        switch (n.kind) {
            case "Text" -> out.add(style(in, n, Values.str(n.content)));
            case "Image" -> out.add(style(in, n, "[image " + Values.str(n.content) + "]"));
            case "Button" -> out.add(style(in, n, "[ " + Values.str(n.content) + " ]"));
            case "Toggle" -> out.add(style(in, n, (Values.truthy(n.props.get("on")) ? "(●) " : "( ) ") + Values.str(n.content)));
            case "ProgressBar" -> {
                double v = Values.toDouble(n.content), total = Values.toDouble(n.props.getOrDefault("total", 1.0));
                int filled = (int) Math.round(Math.max(0, Math.min(1, v / total)) * 20);
                out.add(in.colour("#e7a3ad", "█".repeat(filled)) + in.colour("#331a26", "░".repeat(20 - filled)));
            }
            case "Spacer" -> out.add("");
            case "Divider" -> out.add("\u0000divider");
            case "HStack" -> {
                List<String> parts = new ArrayList<>();
                for (UINode c : n.children) parts.add(String.join(" ", draw(in, c)));
                long sp = n.props.get("spacing") instanceof Long l ? Math.max(1, l / 4) : 2;
                out.add(String.join(" ".repeat((int) sp), parts));
            }
            default -> { // VStack, ZStack, Group, Section
                long spacing = n.props.get("spacing") instanceof Long l ? l : 0;
                boolean first = true;
                for (UINode c : n.children) {
                    if (!first) for (long k = 0; k < spacing / 12; k++) out.add("");
                    first = false;
                    out.addAll(draw(in, c));
                }
            }
        }
        return out;
    }

    private static String style(Interpreter in, UINode n, String text) {
        Object c = n.props.get("color");
        if (c == null) c = n.props.get("colour");
        if (c == null) c = n.props.get("foreground");
        String hex = null;
        if (c instanceof Sym s) hex = COLOURS.get(s.name);
        else if (c instanceof String s && s.startsWith("#") && s.length() == 7) hex = s;
        else if (c instanceof String s) hex = COLOURS.get(s);
        String out = hex != null ? in.colour(hex, text) : text;
        if (in.color && Values.truthy(n.props.get("bold"))) out = "\u001b[1m" + out + "\u001b[22m";
        return out;
    }

    static int visible(String s) {
        String plain = s.replaceAll("\u001b\\[[0-9;]*m", "");
        return plain.codePointCount(0, plain.length());
    }
}
