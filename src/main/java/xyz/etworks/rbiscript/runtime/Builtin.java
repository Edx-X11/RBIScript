package xyz.etworks.rbiscript.runtime;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** The built-in methods and properties of strings, numbers, lists, tables, paths, results and the rest. */
final class Builtin {

    private Builtin() {
    }

    static Object of(Interpreter in, Object obj, String name) {
        Object common = common(in, obj, name);
        if (common != Methods.NONE) return common;
        return switch (obj) {
            case String s -> string(in, s, name);
            case Long l -> number(in, l, name);
            case Double d -> number(in, d, name);
            case BigDecimal d -> number(in, d, name);
            case Quantity q -> quantity(in, q, name);
            case List<?> l -> list(in, cast(l), name);
            case Tuple t -> tuple(in, t, name);
            case RTable t -> table(in, t, name);
            case RRange r -> range(in, r, name);
            case RPath p -> path(in, p, name);
            case ShellResult r -> result(in, r, name);
            case RError e -> error(in, e, name);
            case Sym s -> name.equals("name") ? s.name : Methods.NONE;
            case RTask t -> task(in, t, name);
            case RChannel c -> channel(in, c, name);
            case RCoroutine c -> coroutine(in, c, name);
            case RTimer t -> switch (name) {
                case "cancel" -> fn("cancel", a -> t.cancel());
                case "ms" -> t.millis;
                default -> Methods.NONE;
            };
            case RCallable f -> callable(in, f, name);
            case UINode n -> Ui.nodeMember(in, n, name);
            case Peg p -> Peg.member(in, p, name);
            case Boolean b -> Methods.NONE;
            default -> Methods.NONE;
        };
    }

    @SuppressWarnings("unchecked")
    private static List<Object> cast(List<?> l) {
        return (List<Object>) l;
    }

    private static NativeFn fn(String name, Native f) {
        return new NativeFn(name, f);
    }

    /** Methods every value has. */
    private static Object common(Interpreter in, Object obj, String name) {
        return switch (name) {
            case "to_string", "toString", "str" -> fn("to_string", a -> Values.str(obj));
            case "repr" -> fn("repr", a -> Values.repr(obj));
            case "type", "type_name" -> obj instanceof RTable t && t.has(name) ? Methods.NONE : Values.typeName(obj);
            case "is_null" -> false;
            default -> Methods.NONE;
        };
    }

    // ============================================================================================== objects

    static Object objectBuiltin(Interpreter in, RObject o, String name) {
        switch (name) {
            case "emit", "send_event", "send_custom_event" -> {
                return fn("emit", a -> Behaviors.emit(in, o, a.get(0), new ArrayList<>(a.pos.subList(1, a.size())), a.named, a.block));
            }
            case "observe", "on_sync" -> {
                return fn(name, a -> Behaviors.observe(o, a.fnArg(0)));
            }
            case "sync" -> {
                return fn(name, a -> Behaviors.sync(in, o));
            }
            case "pending_changes", "dirty" -> {
                return RTable.of(new java.util.LinkedHashMap<>(o.dirty));
            }
            case "fields" -> {
                RTable t = new RTable();
                for (var e : o.fields.entrySet()) {
                    var d = o.cls.field(e.getKey());
                    if (d == null || !"priv".equals(d.vis())) t.map.put(e.getKey(), e.getValue());
                }
                return t;
            }
            case "render" -> {
                if (o.cls.kind.equals("view")) return fn("render", a -> {
                    String text = Ui.render(in, in.renderView(o));
                    if (a.flag("quiet", false)) return text;
                    in.out.println(text);
                    return text;
                });
                return Methods.NONE;
            }
            case "press", "tap", "click" -> {
                if (o.cls.kind.equals("view")) return fn("press", a -> Ui.press(in, o, a.str(0)));
                return Methods.NONE;
            }
            case "tree" -> {
                if (o.cls.kind.equals("view")) return fn("tree", a -> new ArrayList<Object>(in.renderView(o)));
                return Methods.NONE;
            }
            case "show", "open" -> { // a real window (needs a screen)
                if (!o.cls.kind.equals("view")) return Methods.NONE;
                return fn(name, a -> {
                    Object h = a.named("height", null);
                    return ViewWindow.show(in, o, a.str(0, "title", o.cls.name), (int) a.integer(1, "width", 420),
                            h == null ? null : (int) Types.toLong(h), Gfx.Theme.of(a.named("theme", null)));
                });
            }
            case "snapshot", "save_picture" -> { // draws it to a PNG, no screen needed
                if (!o.cls.kind.equals("view")) return Methods.NONE;
                return fn(name, a -> {
                    java.nio.file.Path p = Fs.path(in, a.get(0));
                    Object h = a.named("height", null);
                    double scale = a.named("scale", 1L) instanceof Number n ? n.doubleValue() : 1.0;
                    Caps.write(p);
                    try {
                        int[] size = Gfx.snapshot(in.renderView(o), p.toFile(), (int) a.integer(1, "width", 420),
                                h == null ? null : (int) Types.toLong(h), Gfx.Theme.of(a.named("theme", null)), Math.max(0.5, Math.min(4, scale)));
                        RTable t = new RTable();
                        t.put("path", new RPath(p));
                        t.put("width", (long) size[0]);
                        t.put("height", (long) size[1]);
                        return t;
                    } catch (java.io.IOException e) {
                        throw RbisException.of("IOError", "Can't save the picture to " + p + ": " + e.getMessage());
                    }
                });
            }
            case "layout" -> { // where each piece lands, as tables: for tests
                if (!o.cls.kind.equals("view")) return Methods.NONE;
                return fn(name, a -> {
                    java.awt.image.BufferedImage probe = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D g = probe.createGraphics();
                    Gfx.hints(g);
                    Object h = a.named("height", null);
                    Gfx.Box root = Gfx.layout(in.renderView(o), (int) a.integer(0, "width", 420), h == null ? null : (int) Types.toLong(h), g);
                    g.dispose();
                    return Gfx.boxes(root);
                });
            }
            case "class", "type" -> {
                return o.cls;
            }
            case "is_owner" -> {
                return fn("is_owner", a -> o.owner == Thread.currentThread());
            }
            case "register_timer", "register_for_update", "register_for_single_update" -> {
                return fn(name, a -> {
                    long ms = Interpreter.toMillis(a.get(0));
                    if (o.timer != null) o.timer.cancel();
                    RTimer t = in.schedule(ms, o.cls.name + " timer", () -> {
                        RFunction h = o.event("timer");
                        if (h == null) h = o.event("update");
                        if (h != null) in.callFunction(h.bind(o), CallArgs.of(in));
                    });
                    o.timer = t;
                    return t;
                });
            }
            case "cancel_timer", "unregister_for_update" -> {
                return fn(name, a -> o.timer != null && o.timer.cancel());
            }
            case "register_event", "register_for_event" -> {
                return fn(name, a -> {
                    for (Object ev : a.pos) in.events.subscribe(o, ev instanceof Sym s ? s.name : Values.str(ev));
                    return null;
                });
            }
            case "unregister_event", "unregister_for_event" -> {
                return fn(name, a -> {
                    for (Object ev : a.pos) in.events.unsubscribe(o, ev instanceof Sym s ? s.name : Values.str(ev));
                    return null;
                });
            }
            case "goto_state", "set_state" -> {
                return fn(name, a -> {
                    Object target = a.get(0, null);
                    String next = target == null ? null : target instanceof Sym s ? s.name : Values.str(target);
                    if (next != null && o.cls.state(next) == null) {
                        throw RbisException.value(o.cls.name + " has no state " + next + ".").error
                                .hint("Its states are: " + String.join(", ", o.cls.states.keySet())).raise();
                    }
                    if (o.state != null) {
                        RClass old = o.cls.state(o.state);
                        if (old != null && old.events.get("exit") != null) in.callFunction(old.events.get("exit").bind(o), CallArgs.of(in));
                    }
                    o.state = next;
                    if (next != null) {
                        RClass now = o.cls.state(next);
                        if (now.events.get("enter") != null) in.callFunction(now.events.get("enter").bind(o), CallArgs.of(in));
                    }
                    return null;
                });
            }
            case "state" -> {
                return o.state == null ? null : Sym.of(o.state);
            }
            case "syncs" -> {
                return (long) o.syncs;
            }
            case "owned" -> {
                return o.owner != null;
            }
            case "copy", "clone" -> {
                return fn("copy", a -> {
                    RObject c = new RObject(o.cls);
                    c.fields.putAll(o.fields);
                    return c;
                });
            }
            default -> {
                return Methods.NONE;
            }
        }
    }

    // ============================================================================================== strings

    private static Object string(Interpreter in, String s, String name) {
        return switch (name) {
            case "length", "len", "size", "count" -> name.equals("count")
                    ? fn("count", a -> a.size() == 0 ? (long) s.codePointCount(0, s.length()) : (long) countOf(s, a.str(0)))
                    : name.equals("length") ? (Object) (long) s.codePointCount(0, s.length())
                    : fn(name, a -> (long) s.codePointCount(0, s.length()));
            case "upper", "to_upper", "uppercase" -> fn(name, a -> s.toUpperCase(Locale.ROOT));
            case "lower", "to_lower", "lowercase" -> fn(name, a -> s.toLowerCase(Locale.ROOT));
            case "trim", "strip" -> fn(name, a -> a.size() == 0 ? s.strip() : trimChars(s, a.str(0), true, true));
            case "trim_start", "lstrip" -> fn(name, a -> a.size() == 0 ? s.stripLeading() : trimChars(s, a.str(0), true, false));
            case "trim_end", "rstrip" -> fn(name, a -> a.size() == 0 ? s.stripTrailing() : trimChars(s, a.str(0), false, true));
            case "split" -> fn("split", a -> {
                if (a.size() == 0) return Methods.words(s);
                String sep = a.str(0);
                long limit = a.integer(1, "limit", -1);
                List<Object> out = new ArrayList<>();
                if (sep.isEmpty()) {
                    s.codePoints().forEach(cp -> out.add(new String(Character.toChars(cp))));
                    return out;
                }
                for (String part : s.split(Pattern.quote(sep), limit < 0 ? -1 : (int) limit)) out.add(part);
                return out;
            });
            case "words" -> fn("words", a -> Methods.words(s));
            case "lines" -> fn("lines", a -> {
                List<Object> out = new ArrayList<>();
                if (s.isEmpty()) return out;
                for (String ln : s.split("\r?\n", -1)) out.add(ln);
                if (!out.isEmpty() && out.get(out.size() - 1).equals("")) out.remove(out.size() - 1);
                return out;
            });
            case "chars" -> fn("chars", a -> Methods.toList(in, s, "chars"));
            case "contains", "includes" -> fn(name, a -> s.contains(a.str(0)));
            case "starts_with", "startswith" -> fn(name, a -> s.startsWith(a.str(0)));
            case "ends_with", "endswith" -> fn(name, a -> s.endsWith(a.str(0)));
            case "replace" -> fn("replace", a -> s.replace(a.str(0), a.str(1)));
            case "replace_first" -> fn("replace_first", a -> s.replaceFirst(Pattern.quote(a.str(0)), java.util.regex.Matcher.quoteReplacement(a.str(1))));
            case "find", "index_of" -> fn(name, a -> {
                int i = s.indexOf(a.str(0));
                return i < 0 ? (name.equals("find") ? null : -1L) : (long) s.codePointCount(0, i);
            });
            case "repeat" -> fn("repeat", a -> s.repeat((int) a.integer(0)));
            case "reverse", "reversed" -> fn(name, a -> new StringBuilder(s).reverse().toString());
            case "is_empty" -> fn("is_empty", a -> s.isEmpty());
            case "is_blank" -> fn("is_blank", a -> s.isBlank());
            case "is_digit", "is_number", "is_numeric" -> fn(name, a -> !s.isEmpty() && s.strip().matches("-?\\d+(\\.\\d+)?"));
            case "to_int", "parse_int" -> fn(name, a -> Types.toLong(s));
            case "to_float", "parse_float" -> fn(name, a -> Types.cast(in, s, new xyz.etworks.rbiscript.lang.TypeRef.Named("Float", List.of(), null), null, false));
            case "to_path" -> fn(name, a -> RPath.of(s));
            case "to_sym", "to_symbol" -> fn(name, a -> Sym.of(s));
            case "pad_left", "pad_start" -> fn(name, a -> pad(s, (int) a.integer(0), a.size() > 1 ? a.str(1) : " ", true));
            case "pad_right", "pad_end" -> fn(name, a -> pad(s, (int) a.integer(0), a.size() > 1 ? a.str(1) : " ", false));
            case "center" -> fn(name, a -> {
                int w = (int) a.integer(0);
                int len = s.codePointCount(0, s.length());
                if (len >= w) return s;
                int left = (w - len) / 2;
                return " ".repeat(left) + s + " ".repeat(w - len - left);
            });
            case "capitalize" -> fn(name, a -> s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1));
            case "title" -> fn(name, a -> {
                StringBuilder sb = new StringBuilder();
                boolean up = true;
                for (char c : s.toCharArray()) {
                    sb.append(up ? Character.toUpperCase(c) : c);
                    up = Character.isWhitespace(c) || c == '-' || c == '_';
                }
                return sb.toString();
            });
            case "substring", "substr" -> fn(name, a -> Methods.slice(in, s, a.get(0), a.get(1, null)));
            case "slice" -> fn(name, a -> Methods.slice(in, s, a.get(0, null), a.get(1, null)));
            case "matches" -> fn(name, a -> Pattern.compile(a.str(0)).matcher(s).find());
            case "find_all", "scan" -> fn(name, a -> Methods.regexAll(s, a.str(0)));
            case "regex_replace", "sub" -> fn(name, a -> s.replaceAll(a.str(0), a.str(1)));
            case "format" -> fn("format", a -> {
                if (!a.named.isEmpty()) {
                    String out = s;
                    for (var e : a.named.entrySet()) out = out.replace("{" + e.getKey() + "}", Values.str(e.getValue()));
                    return out;
                }
                return Methods.format(in, s, a.pos);
            });
            case "bytes" -> fn(name, a -> {
                List<Object> out = new ArrayList<>();
                for (byte b : s.getBytes(StandardCharsets.UTF_8)) out.add((long) (b & 0xFF));
                return out;
            });
            case "sha256", "hash" -> fn(name, a -> Builtins.sha256(s.getBytes(StandardCharsets.UTF_8)));
            case "json", "parse_json" -> fn(name, a -> Json.parse(s));
            case "first" -> s.isEmpty() ? null : new String(Character.toChars(s.codePointAt(0)));
            case "last" -> s.isEmpty() ? null : Methods.index(in, s, -1L);
            default -> Methods.NONE;
        };
    }

    private static int countOf(String s, String sub) {
        if (sub.isEmpty()) return 0;
        int n = 0, i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) {
            n++;
            i += sub.length();
        }
        return n;
    }

    private static String trimChars(String s, String chars, boolean start, boolean end) {
        int a = 0, b = s.length();
        while (start && a < b && chars.indexOf(s.charAt(a)) >= 0) a++;
        while (end && b > a && chars.indexOf(s.charAt(b - 1)) >= 0) b--;
        return s.substring(a, b);
    }

    private static String pad(String s, int w, String with, boolean left) {
        int len = s.codePointCount(0, s.length());
        if (len >= w || with.isEmpty()) return s;
        StringBuilder p = new StringBuilder();
        while (p.length() < w - len) p.append(with);
        String padding = p.substring(0, w - len);
        return left ? padding + s : s + padding;
    }

    // ============================================================================================== numbers

    private static Object number(Interpreter in, Object n, String name) {
        String alias = Quantity.ALIASES.get(name);
        if (Quantity.TIME.containsKey(name) || Quantity.DATA.containsKey(name) || alias != null) {
            String unit = alias != null ? alias : name;
            return n instanceof Long l ? new Quantity(l, unit, true) : new Quantity(Values.toDouble(n), unit, false);
        }
        return switch (name) {
            case "times" -> fn("times", a -> {
                RCallable f = a.fnArg(0);
                long count = Types.toLong(n);
                for (long i = 0; i < count; i++) in.call(f, i);
                return null;
            });
            // 1.up_to(5) and 10.down_to(1) are ranges; with a block (Ruby-style) they run it for each number
            case "upto", "up_to", "downto", "down_to" -> fn(name, a -> {
                boolean down = name.startsWith("down");
                RRange r = new RRange(Types.toLong(n), a.integer(0), true, down ? -1 : 1);
                RCallable f = a.block != null ? a.block : a.size() > 1 ? a.fnArg(1) : null;
                if (f == null) return r;
                for (Object i : r) in.call(f, i);
                return null;
            });
            case "abs" -> fn("abs", a -> n instanceof Long l ? (Object) Math.abs(l) : n instanceof BigDecimal d ? d.abs() : (Object) Math.abs(Values.toDouble(n)));
            case "round" -> fn("round", a -> {
                if (a.size() > 0) {
                    BigDecimal d = new BigDecimal(Values.str(n)).setScale((int) a.integer(0), java.math.RoundingMode.HALF_UP);
                    return n instanceof BigDecimal ? d : (Object) d.doubleValue();
                }
                return n instanceof Long ? n : (Object) Math.round(Values.toDouble(n));
            });
            case "floor" -> fn("floor", a -> n instanceof Long ? n : (Object) (long) Math.floor(Values.toDouble(n)));
            case "ceil" -> fn("ceil", a -> n instanceof Long ? n : (Object) (long) Math.ceil(Values.toDouble(n)));
            case "clamp" -> fn("clamp", a -> {
                Object lo = a.get(0), hi = a.get(1);
                if (Values.compare(n, lo) < 0) return lo;
                if (Values.compare(n, hi) > 0) return hi;
                return n;
            });
            case "to_int", "int" -> fn(name, a -> Types.toLong(n));
            case "to_float", "float" -> fn(name, a -> Values.toDouble(n));
            case "to_dec" -> fn(name, a -> Ops.dec(n));
            case "hex" -> fn("hex", a -> Long.toHexString(Types.toLong(n)));
            case "bin" -> fn("bin", a -> Long.toBinaryString(Types.toLong(n)));
            case "is_even" -> fn(name, a -> Types.toLong(n) % 2 == 0);
            case "is_odd" -> fn(name, a -> Types.toLong(n) % 2 != 0);
            case "sqrt" -> fn(name, a -> Math.sqrt(Values.toDouble(n)));
            case "pow" -> fn(name, a -> Ops.binary(in, "**", n, a.get(0)));
            case "fmt", "format" -> fn(name, a -> Methods.format(in, a.str(0), List.of(n)));
            case "percent" -> new Quantity(Values.toDouble(n), "%", n instanceof Long);
            case "mb", "gb", "kb", "bytes" -> new Quantity(Values.toDouble(n), name, n instanceof Long);
            default -> Methods.NONE;
        };
    }

    private static Object quantity(Interpreter in, Quantity q, String name) {
        if (Quantity.family(name) != null && Quantity.family(name) == Quantity.family(q.unit())) return q.to(name);
        return switch (name) {
            case "value", "number" -> q.number();
            case "unit" -> q.unit();
            case "to" -> fn("to", a -> q.to(a.get(0) instanceof Sym s ? s.name : Values.str(a.get(0)))); // .to(:sec) or .to("sec")
            case "ms_total", "millis" -> q.millis();
            case "seconds_total", "secs" -> q.seconds();
            case "abs" -> fn("abs", a -> new Quantity(Math.abs(q.value()), q.unit(), q.whole()));
            case "round" -> fn("round", a -> new Quantity(Math.round(q.value()), q.unit(), true));
            default -> Methods.NONE;
        };
    }

    // ============================================================================================== lists

    private static Object list(Interpreter in, List<Object> l, String name) {
        return switch (name) {
            case "length", "count", "len", "size" -> name.equals("length") ? (Object) (long) l.size()
                    : fn(name, a -> {
                        if (a.size() == 0 && a.block == null) return (long) l.size();
                        RCallable f = a.fnArg(0);
                        long c = 0;
                        for (Object o : new ArrayList<>(l)) if (Values.truthy(in.call(f, o))) c++;
                        return c;
                    });
            case "push", "append", "add" -> fn(name, a -> {
                l.addAll(a.pos);
                return l;
            });
            case "pop" -> fn("pop", a -> {
                if (l.isEmpty()) throw RbisException.of("IndexError", "Can't pop from an empty list.");
                return l.remove(a.size() > 0 ? Methods.listIndex(l.size(), a.get(0)) : l.size() - 1);
            });
            case "shift", "pop_front" -> fn(name, a -> {
                if (l.isEmpty()) throw RbisException.of("IndexError", "Can't take from an empty list.");
                return l.remove(0);
            });
            case "unshift", "push_front", "prepend" -> fn(name, a -> {
                l.addAll(0, a.pos);
                return l;
            });
            case "insert" -> fn("insert", a -> {
                long i = a.integer(0);
                if (i < 0) i += l.size() + 1;
                if (i < 0 || i > l.size()) throw RbisException.of("IndexError", "Can't insert at " + a.get(0) + ".");
                l.add((int) i, a.get(1));
                return l;
            });
            case "remove" -> fn("remove", a -> {
                for (int i = 0; i < l.size(); i++) {
                    if (Values.equal(l.get(i), a.get(0))) {
                        l.remove(i);
                        return true;
                    }
                }
                return false;
            });
            case "remove_at" -> fn(name, a -> l.remove(Methods.listIndex(l.size(), a.get(0))));
            case "clear" -> fn("clear", a -> {
                l.clear();
                return l;
            });
            case "extend", "concat" -> fn(name, a -> {
                if (name.equals("concat")) {
                    List<Object> out = new ArrayList<>(l);
                    out.addAll(a.list(0));
                    return out;
                }
                l.addAll(a.list(0));
                return l;
            });
            case "contains", "includes", "has" -> fn(name, a -> Methods.contains(in, l, a.get(0)));
            case "index_of" -> fn(name, a -> {
                for (int i = 0; i < l.size(); i++) if (Values.equal(l.get(i), a.get(0))) return (long) i;
                return -1L;
            });
            case "first" -> fn("first", a -> {
                if (a.size() == 0 && a.block == null) return l.isEmpty() ? null : l.get(0);
                RCallable f = a.fnArg(0);
                for (Object o : new ArrayList<>(l)) if (Values.truthy(in.call(f, o))) return o;
                return null;
            });
            case "find" -> fn("find", a -> {
                RCallable f = a.fnArg(0);
                for (Object o : new ArrayList<>(l)) if (Values.truthy(in.call(f, o))) return o;
                return null;
            });
            case "find_index" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                for (int i = 0; i < l.size(); i++) if (Values.truthy(in.call(f, l.get(i)))) return (long) i;
                return -1L;
            });
            case "last" -> fn("last", a -> l.isEmpty() ? null : l.get(l.size() - 1));
            case "is_empty" -> fn(name, a -> l.isEmpty());
            case "map", "select" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                List<Object> out = new ArrayList<>(l.size());
                for (Object o : new ArrayList<>(l)) out.add(in.call(f, o));
                return out;
            });
            case "flat_map" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                List<Object> out = new ArrayList<>();
                for (Object o : new ArrayList<>(l)) out.addAll(Methods.toList(in, in.call(f, o), "flat_map"));
                return out;
            });
            case "filter", "where" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                List<Object> out = new ArrayList<>();
                for (Object o : new ArrayList<>(l)) if (Values.truthy(in.call(f, o))) out.add(o);
                return out;
            });
            case "reject" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                List<Object> out = new ArrayList<>();
                for (Object o : new ArrayList<>(l)) if (!Values.truthy(in.call(f, o))) out.add(o);
                return out;
            });
            case "reduce", "fold", "aggregate" -> fn(name, a -> {
                RCallable f;
                Object acc;
                int start;
                if (a.size() >= 2) {
                    acc = a.get(0);
                    f = (RCallable) a.get(1);
                    start = 0;
                } else if (a.size() == 1 && a.get(0) instanceof RCallable c && a.block == null) {
                    if (l.isEmpty()) throw RbisException.value("Can't reduce an empty list without a starting value.");
                    f = c;
                    acc = l.get(0);
                    start = 1;
                } else {
                    acc = a.get(0, null);
                    f = a.block;
                    start = 0;
                }
                for (int i = start; i < l.size(); i++) acc = in.call(f, acc, l.get(i));
                return acc;
            });
            case "each", "for_each" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                for (Object o : new ArrayList<>(l)) in.call(f, o);
                return null;
            });
            case "each_with_index", "enumerate" -> name.equals("enumerate") ? fn(name, a -> {
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < l.size(); i++) out.add(new Tuple(Collections.unmodifiableList(new ArrayList<>(java.util.Arrays.asList((long) i, l.get(i))))));
                return out;
            }) : fn(name, a -> {
                RCallable f = a.fnArg(0);
                List<Object> copy = new ArrayList<>(l);
                for (int i = 0; i < copy.size(); i++) in.call(f, copy.get(i), (long) i);
                return null;
            });
            case "sort" -> fn("sort", a -> {
                l.sort(a.size() > 0 || a.block != null ? comparator(in, a) : Methods.natural());
                return l;
            });
            case "sorted" -> fn("sorted", a -> {
                List<Object> out = new ArrayList<>(l);
                out.sort(a.size() > 0 || a.block != null ? comparator(in, a) : Methods.natural());
                if (a.flag("desc", false) || a.flag("reverse", false)) Collections.reverse(out);
                return out;
            });
            case "sort_by", "order_by" -> fn(name, a -> {
                List<Object> out = new ArrayList<>(l);
                out.sort(Methods.by(in, a.fnArg(0)));
                Object dir = a.get(1, a.named("order", null));
                if (dir instanceof Sym s && s.name.equals("desc") || a.flag("desc", false)) Collections.reverse(out);
                return out;
            });
            case "order_by_desc", "sort_by_desc" -> fn(name, a -> {
                List<Object> out = new ArrayList<>(l);
                out.sort(Methods.by(in, a.fnArg(0)).reversed());
                return out;
            });
            case "reverse" -> fn("reverse", a -> {
                Collections.reverse(l);
                return l;
            });
            case "reversed" -> fn("reversed", a -> {
                List<Object> out = new ArrayList<>(l);
                Collections.reverse(out);
                return out;
            });
            case "decode" -> fn("decode", a -> { // [82, 66, 73].decode() == "RBI": bytes (0-255) as UTF-8 text
                byte[] b = new byte[l.size()];
                for (int i = 0; i < b.length; i++) {
                    long v = Types.toLong(l.get(i));
                    if (v < 0 || v > 255) throw RbisException.value("decode() takes bytes (0 to 255), and item " + i + " is " + v + ".");
                    b[i] = (byte) v;
                }
                int end = b.length;
                if (!a.flag("keep_nul", false)) for (int i = 0; i < b.length; i++) if (b[i] == 0) { end = i; break; } // C strings stop at NUL
                return new String(b, 0, end, StandardCharsets.UTF_8);
            });
            case "join" -> fn("join", a -> {
                String sep = a.size() > 0 ? a.str(0) : "";
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < l.size(); i++) {
                    if (i > 0) sb.append(sep);
                    sb.append(Values.str(l.get(i)));
                }
                return sb.toString();
            });
            case "sum" -> fn("sum", a -> {
                Object acc = 0L;
                for (Object o : l) acc = Ops.add(acc, a.size() > 0 || a.block != null ? in.call(a.fnArg(0), o) : o);
                return acc;
            });
            case "min", "max" -> fn(name, a -> {
                if (l.isEmpty()) return null;
                Comparator<Object> c = a.size() > 0 || a.block != null ? Methods.by(in, a.fnArg(0)) : Methods.natural();
                return name.equals("min") ? Collections.min(l, c) : Collections.max(l, c);
            });
            case "avg", "average", "mean" -> fn(name, a -> {
                if (l.isEmpty()) return null;
                double total = 0;
                for (Object o : l) total += Values.toDouble(o);
                return total / l.size();
            });
            case "any" -> fn("any", a -> {
                if (a.size() == 0 && a.block == null) {
                    for (Object o : l) if (Values.truthy(o)) return true;
                    return false;
                }
                RCallable f = a.fnArg(0);
                for (Object o : new ArrayList<>(l)) if (Values.truthy(in.call(f, o))) return true;
                return false;
            });
            case "all" -> fn("all", a -> {
                if (a.size() == 0 && a.block == null) {
                    for (Object o : l) if (!Values.truthy(o)) return false;
                    return true;
                }
                RCallable f = a.fnArg(0);
                for (Object o : new ArrayList<>(l)) if (!Values.truthy(in.call(f, o))) return false;
                return true;
            });
            case "none" -> fn("none", a -> {
                RCallable f = a.fnArg(0);
                for (Object o : new ArrayList<>(l)) if (Values.truthy(in.call(f, o))) return false;
                return true;
            });
            case "take" -> fn("take", a -> new ArrayList<>(l.subList(0, (int) Math.max(0, Math.min(l.size(), a.integer(0))))));
            case "skip", "drop" -> fn(name, a -> new ArrayList<>(l.subList((int) Math.max(0, Math.min(l.size(), a.integer(0))), l.size())));
            case "take_while" -> fn(name, a -> {
                List<Object> out = new ArrayList<>();
                for (Object o : l) {
                    if (!Values.truthy(in.call(a.fnArg(0), o))) break;
                    out.add(o);
                }
                return out;
            });
            case "distinct", "unique", "uniq" -> fn(name, a -> Methods.distinct(l));
            case "group_by" -> fn(name, a -> Methods.groupBy(in, l, a.fnArg(0)));
            case "partition" -> fn(name, a -> {
                List<Object> yes = new ArrayList<>(), no = new ArrayList<>();
                for (Object o : new ArrayList<>(l)) (Values.truthy(in.call(a.fnArg(0), o)) ? yes : no).add(o);
                return new Tuple(List.of(yes, no));
            });
            case "chunk", "chunks" -> fn(name, a -> {
                int size = (int) a.integer(0);
                if (size <= 0) throw RbisException.value("Chunk size must be at least 1.");
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < l.size(); i += size) out.add(new ArrayList<>(l.subList(i, Math.min(l.size(), i + size))));
                return out;
            });
            case "flatten" -> fn("flatten", a -> {
                List<Object> out = new ArrayList<>();
                for (Object o : l) {
                    if (o instanceof List<?> inner) out.addAll(inner);
                    else out.add(o);
                }
                return out;
            });
            case "zip" -> fn("zip", a -> {
                List<Object> other = a.list(0);
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < Math.min(l.size(), other.size()); i++) {
                    out.add(new Tuple(Collections.unmodifiableList(new ArrayList<>(java.util.Arrays.asList(l.get(i), other.get(i))))));
                }
                return out;
            });
            case "slice" -> fn(name, a -> Methods.slice(in, l, a.get(0, null), a.get(1, null)));
            case "copy", "clone" -> fn(name, a -> new ArrayList<>(l));
            case "shuffle", "shuffled" -> fn(name, a -> {
                List<Object> out = new ArrayList<>(l);
                Collections.shuffle(out);
                return out;
            });
            case "random", "sample" -> fn(name, a -> l.isEmpty() ? null : l.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(l.size())));
            case "to_table", "to_map" -> fn(name, a -> {
                RTable t = new RTable();
                for (Object o : l) {
                    List<Object> pair = Methods.toList(in, o, "to_map");
                    if (pair.size() != 2) throw RbisException.value("to_map needs a list of [key, value] pairs.");
                    t.set(pair.get(0), pair.get(1));
                }
                return t;
            });
            case "to_set" -> fn(name, a -> Methods.unique(l));
            case "to_tuple" -> fn(name, a -> new Tuple(Collections.unmodifiableList(new ArrayList<>(l))));
            default -> Methods.NONE;
        };
    }

    private static Comparator<Object> comparator(Interpreter in, CallArgs a) {
        RCallable f = a.fnArg(0);
        if (f instanceof RFunction rf && rf.params.size() >= 2 && !rf.params.get(1).name().equals("it")) {
            return (x, y) -> (int) Types.toLong(in.call(f, x, y));
        }
        return Methods.by(in, f);
    }

    private static Object tuple(Interpreter in, Tuple t, String name) {
        return switch (name) {
            case "length", "len", "size" -> (long) t.items().size();
            case "to_list" -> fn(name, a -> new ArrayList<>(t.items()));
            case "first" -> t.items().isEmpty() ? null : t.items().get(0);
            case "last" -> t.items().isEmpty() ? null : t.items().get(t.items().size() - 1);
            default -> {
                if (name.matches("_\\d+") || name.matches("\\d+")) {
                    int i = Integer.parseInt(name.replace("_", ""));
                    yield t.items().get(Methods.listIndex(t.items().size(), (long) i));
                }
                yield Methods.NONE;
            }
        };
    }

    // ============================================================================================== tables

    private static Object table(Interpreter in, RTable t, String name) {
        return switch (name) {
            case "keys" -> fn("keys", a -> {
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < t.arr.size(); i++) out.add((long) i);
                out.addAll(t.map.keySet());
                return out;
            });
            case "values" -> fn("values", a -> {
                List<Object> out = new ArrayList<>(t.arr);
                out.addAll(t.map.values());
                return out;
            });
            case "items", "entries", "pairs" -> fn(name, a -> {
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < t.arr.size(); i++) out.add(new Tuple(Collections.unmodifiableList(new ArrayList<>(java.util.Arrays.asList((long) i, t.arr.get(i))))));
                for (var e : t.map.entrySet()) out.add(new Tuple(Collections.unmodifiableList(new ArrayList<>(java.util.Arrays.asList(e.getKey(), e.getValue())))));
                return out;
            });
            case "list" -> new ArrayList<>(t.arr);
            case "get" -> fn("get", a -> t.has(a.get(0)) ? t.get(a.get(0)) : a.get(1, null));
            case "has", "contains_key", "has_key", "contains" -> fn(name, a -> t.has(a.get(0)));
            case "set", "put" -> fn(name, a -> {
                t.set(a.get(0), a.get(1));
                return t;
            });
            case "remove", "delete" -> fn(name, a -> t.remove(a.get(0)));
            case "length", "len", "size", "count" -> name.equals("length") ? (Object) (long) t.size() : fn(name, a -> (long) t.size());
            case "is_empty" -> fn(name, a -> t.size() == 0);
            case "push", "append", "add" -> fn(name, a -> {
                t.arr.addAll(a.pos);
                return t;
            });
            case "merge", "update" -> fn(name, a -> {
                Object o = a.get(0);
                if (!(o instanceof RTable other)) throw RbisException.type("merge needs another table.");
                t.arr.addAll(other.arr);
                t.map.putAll(other.map);
                return t;
            });
            case "each", "for_each" -> fn(name, a -> {
                RCallable f = a.fnArg(0);
                for (int i = 0; i < t.arr.size(); i++) in.call(f, (long) i, t.arr.get(i));
                for (var e : new ArrayList<>(t.map.entrySet())) in.call(f, e.getKey(), e.getValue());
                return null;
            });
            case "map_values" -> fn(name, a -> {
                RTable out = new RTable();
                for (Object o : t.arr) out.arr.add(in.call(a.fnArg(0), o));
                for (var e : t.map.entrySet()) out.map.put(e.getKey(), in.call(a.fnArg(0), e.getValue()));
                return out;
            });
            case "filter", "where" -> fn(name, a -> {
                RTable out = new RTable();
                for (var e : t.map.entrySet()) if (Values.truthy(in.call(a.fnArg(0), e.getKey(), e.getValue()))) out.map.put(e.getKey(), e.getValue());
                for (Object o : t.arr) if (Values.truthy(in.call(a.fnArg(0), o))) out.arr.add(o);
                return out;
            });
            case "copy", "clone" -> fn(name, a -> {
                RTable out = new RTable();
                out.arr.addAll(t.arr);
                out.map.putAll(t.map);
                return out;
            });
            case "to_json", "json" -> fn(name, a -> Json.stringify(t, a.flag("pretty", false)));
            default -> Methods.NONE;
        };
    }

    private static Object range(Interpreter in, RRange r, String name) {
        return switch (name) {
            case "step", "by" -> fn(name, a -> {
                long st = a.integer(0);
                if (st == 0) throw RbisException.value("A range's step can't be 0.");
                return new RRange(r.from(), r.to(), r.inclusive(), r.step() < 0 ? -Math.abs(st) : st);
            });
            case "reversed", "reverse" -> fn(name, a -> { // (1..5).reversed() counts 5, 4, 3, 2, 1
                if (r.size() == 0) return new RRange(r.from(), r.from(), false, 1);
                long lastValue = r.from() + (r.size() - 1) * r.step();
                return new RRange(lastValue, r.from(), true, -r.step());
            });
            case "contains" -> fn(name, a -> a.get(0) instanceof Long l && r.contains(l));
            case "to_list", "list" -> fn(name, a -> Methods.toList(in, r, "to_list"));
            case "length", "len", "size", "count" -> name.equals("length") ? (Object) r.size() : fn(name, a -> r.size());
            case "start", "from" -> r.from();
            case "end", "to" -> r.to();
            case "map", "filter", "where", "select", "each", "for_each", "sum", "reduce", "any", "all", "join", "take" ->
                    list(in, Methods.toList(in, r, name), name);
            default -> Methods.NONE;
        };
    }

    // ============================================================================================== paths

    private static Object path(Interpreter in, RPath rp, String name) {
        Path p = rp.path();
        return switch (name) {
            case "name", "file_name" -> p.getFileName() == null ? "" : p.getFileName().toString();
            case "stem" -> {
                String n = p.getFileName() == null ? "" : p.getFileName().toString();
                int dot = n.lastIndexOf('.');
                yield dot > 0 ? n.substring(0, dot) : n;
            }
            case "ext", "extension", "suffix" -> {
                String n = p.getFileName() == null ? "" : p.getFileName().toString();
                int dot = n.lastIndexOf('.');
                yield dot > 0 ? n.substring(dot + 1) : "";
            }
            case "parent" -> p.getParent() == null ? rp : new RPath(p.getParent());
            case "str", "text_path" -> p.toString();
            case "exists" -> fn(name, a -> Disk.exists(p));
            case "is_dir" -> fn(name, a -> Disk.isDirectory(p));
            case "is_file" -> fn(name, a -> Disk.isRegularFile(p));
            case "size" -> fn(name, a -> {
                try {
                    return new Quantity(Disk.size(p), "bytes", true);
                } catch (IOException e) {
                    throw Methods.io(p, e);
                }
            });
            case "read", "read_text" -> fn(name, a -> Methods.readText(p));
            case "read_lines", "lines" -> fn(name, a -> string(in, Methods.readText(p), "lines") instanceof NativeFn f ? f.fn().call(a) : null);
            case "read_json" -> fn(name, a -> Json.parse(Methods.readText(p)));
            case "write", "write_text" -> fn(name, a -> {
                Fs.write(p, Values.str(a.get(0)), false);
                return rp;
            });
            case "append" -> fn(name, a -> {
                Fs.write(p, Values.str(a.get(0)), true);
                return rp;
            });
            case "write_json" -> fn(name, a -> {
                Fs.write(p, Json.stringify(a.get(0), true) + "\n", false);
                return rp;
            });
            case "mkdir" -> fn(name, a -> {
                try {
                    if (a.flag("parents", true)) Disk.createDirectories(p);
                    else Disk.createDirectory(p);
                } catch (IOException e) {
                    throw Methods.io(p, e);
                }
                return rp;
            });
            case "delete", "remove", "rm" -> fn(name, a -> Fs.delete(p, a.flag("recursive", false)));
            case "list", "ls", "children" -> fn(name, a -> Fs.list(p));
            case "glob" -> fn(name, a -> Fs.glob(p, a.str(0)));
            case "join" -> fn(name, a -> {
                Path out = p;
                for (Object o : a.pos) out = out.resolve(Values.str(o));
                return new RPath(out.normalize());
            });
            case "abs", "absolute" -> fn(name, a -> new RPath(p.toAbsolutePath().normalize()));
            case "copy_to" -> fn(name, a -> {
                try {
                    Path dest = Fs.path(in, a.get(0));
                    Disk.copy(p, dest, StandardCopyOption.REPLACE_EXISTING);
                    return new RPath(dest);
                } catch (IOException e) {
                    throw Methods.io(p, e);
                }
            });
            case "move_to", "rename" -> fn(name, a -> {
                try {
                    Path dest = Fs.path(in, a.get(0));
                    Disk.move(p, dest, StandardCopyOption.REPLACE_EXISTING);
                    return new RPath(dest);
                } catch (IOException e) {
                    throw Methods.io(p, e);
                }
            });
            case "touch" -> fn(name, a -> {
                try {
                    if (Disk.exists(p)) Disk.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                    else Disk.write(p, new byte[0], StandardOpenOption.CREATE);
                } catch (IOException e) {
                    throw Methods.io(p, e);
                }
                return rp;
            });
            case "sha256", "hash" -> fn(name, a -> Fs.sha256(p));
            case "walk" -> fn(name, a -> Fs.walk(p));
            default -> Methods.NONE;
        };
    }

    // ============================================================================================== results, errors, async

    private static Object result(Interpreter in, ShellResult r, String name) {
        return switch (name) {
            case "out", "stdout", "output" -> r.out();
            case "err", "stderr" -> r.err();
            case "code", "exit_code", "status" -> (long) r.code();
            case "ok", "success" -> r.ok();
            case "failed" -> !r.ok();
            case "command", "cmd" -> r.command();
            case "lines" -> fn(name, a -> string(in, r.out(), "lines") instanceof NativeFn f ? f.fn().call(a) : null);
            case "json" -> fn(name, a -> Json.parse(r.out()));
            case "check", "or_throw", "unwrap" -> fn(name, a -> {
                if (!r.ok()) throw Shell.failure(r.command(), r.code(), r.out(), r.err());
                return r.out();
            });
            default -> Methods.NONE;
        };
    }

    private static Object error(Interpreter in, RError e, String name) {
        if (e.fields.containsKey(name) && !name.startsWith("__")) return e.fields.get(name);
        return switch (name) {
            case "message", "msg" -> e.message;
            case "kind", "type", "name" -> e.kind;
            case "hint" -> e.hint;
            case "cause" -> e.cause;
            case "line" -> (long) e.line;
            case "trace" -> new ArrayList<Object>(e.trace);
            case "is_a", "is" -> fn(name, a -> e.isA(Values.str(a.get(0))));
            case "code" -> null;
            default -> Methods.NONE;
        };
    }

    private static Object task(Interpreter in, RTask t, String name) {
        return switch (name) {
            case "done", "is_done" -> t.done();
            case "wait", "await", "result" -> fn(name, a -> {
                t.awaited = true;
                return t.await();
            });
            default -> Methods.NONE;
        };
    }

    private static Object channel(Interpreter in, RChannel c, String name) {
        return switch (name) {
            case "send" -> fn(name, a -> {
                c.send(a.get(0));
                return null;
            });
            case "recv", "receive" -> fn(name, a -> {
                boolean[] done = {false};
                Object t = a.arg(0, "timeout", null);
                Object v = c.recv(done, t == null ? -1 : Math.max(1, Interpreter.toMillis(t)));
                return done[0] ? null : v;
            });
            case "try_recv" -> fn(name, a -> { // a value that's already waiting, or null straight away
                boolean[] done = {false};
                Object v = c.recv(done, 0);
                return done[0] || v == RChannel.TIMED_OUT ? null : v;
            });
            case "close" -> fn(name, a -> {
                c.close();
                return null;
            });
            case "closed", "is_closed" -> c.isClosed();
            case "len", "size", "length" -> (long) c.size();
            case "capacity" -> (long) c.capacity;
            default -> Methods.NONE;
        };
    }

    private static Object coroutine(Interpreter in, RCoroutine c, String name) {
        return switch (name) {
            case "resume", "next" -> fn(name, a -> c.resume(a.get(0, null)));
            case "done", "finished", "is_done" -> c.done;
            case "status" -> c.status();
            case "result" -> c.result();
            default -> Methods.NONE;
        };
    }

    private static Object callable(Interpreter in, RCallable f, String name) {
        return switch (name) {
            case "call", "invoke" -> fn(name, a -> f.call(in, a));
            case "name" -> f.name();
            case "arity" -> f instanceof RFunction rf ? (long) rf.params.size() : -1L;
            case "params" -> {
                if (!(f instanceof RFunction rf)) yield new ArrayList<>();
                List<Object> out = new ArrayList<>();
                for (var p : rf.params) out.add(p.name());
                yield out;
            }
            default -> {
                if (f instanceof REnum.Variant v && name.equals("fields")) yield new ArrayList<Object>(v.fieldNames);
                yield Methods.NONE;
            }
        };
    }

    static Map<String, Object> noFields() {
        return Map.of();
    }
}
